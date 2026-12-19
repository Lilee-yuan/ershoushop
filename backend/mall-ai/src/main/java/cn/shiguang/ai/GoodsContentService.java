package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Statement;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阶段九 · AI 内容生成服务（mall-ai）。
 * - 单条/批量生成：每商品一条 GOODS_CONTENT_GENERATE 任务（sourceKey=PRODUCT:{id}），内部走 aiTaskPipeline 异步执行，逐条独立成功/失败；
 * - 生成结果只写 product.pending_title/pending_desc/pending_attrs（不覆盖正式字段），并生成待审记录；
 * - 人工编辑待审内容：版本 +1，旧待审与旧批准全部失效；
 * - 模板版本对比：同一商品用指定两版模板各生成一次返回对照。
 */
@Service
class GoodsContentService {
    private static final Map<String, String> SCENE_NAMES = Map.of(
            "GOODS_TITLE_BOOK", "goods_title",
            "GOODS_TITLE_CLOTHING", "goods_title",
            "GOODS_DESC_BOOK", "goods_desc",
            "GOODS_DESC_CLOTHING", "goods_desc",
            "GOODS_ATTR_FILL", "goods_attr_fill");

    private final JdbcTemplate db;
    private final AiTaskPipeline pipeline;
    private final ContentFactsService factsService;
    private final PromptTemplateService templates;
    private final LlmClient llm;
    private final ContentValidator validator;
    private final AttrDictionaryService dict;

    GoodsContentService(JdbcTemplate db, AiTaskPipeline pipeline, ContentFactsService factsService,
                        PromptTemplateService templates, LlmClient llm, ContentValidator validator,
                        AttrDictionaryService dict) {
        this.db = db;
        this.pipeline = pipeline;
        this.factsService = factsService;
        this.templates = templates;
        this.llm = llm;
        this.validator = validator;
        this.dict = dict;
    }

    // ---------- 单条 / 批量生成 ----------

    Map<String, Object> generate(long productId, Map<String, Object> options) {
        requireProduct(productId);
        return pipeline.create(PipelineTypes.CONTENT, "PRODUCT:" + productId, null, buildInput(productId, options));
    }

    private void requireProduct(long productId) {
        Integer n = db.queryForObject("SELECT COUNT(*) FROM product WHERE id=? AND deleted=FALSE", Integer.class, productId);
        if (n == null || n == 0) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
    }

    private ObjectNode buildInput(long productId, Map<String, Object> options) {
        ObjectNode input = Json.mapper.createObjectNode();
        input.put("productId", productId);
        if (options != null) {
            if (options.get("mockClaim") instanceof String s && !s.isBlank()) input.put("mockClaim", s.trim());
            Object low = options.get("mockLowConfidenceFields");
            if (low instanceof Collection<?> c && !c.isEmpty()) {
                var arr = input.putArray("mockLowConfidenceFields");
                for (Object o : c) if (o != null && !String.valueOf(o).isBlank()) arr.add(String.valueOf(o).trim());
            }
        }
        return input;
    }

    /** 批量生成：按商品 ID 逐条创建独立任务（同一商品去重），单个失败不影响其他。 */
    Map<String, Object> batchGenerate(List<Long> productIds, Map<String, Object> options) {
        if (productIds == null || productIds.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "productIds 不能为空");
        Set<Long> unique = new LinkedHashSet<>();
        for (Long id : productIds) if (id != null) unique.add(id);
        if (unique.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "productIds 不能为空");
        if (unique.size() > 50) throw new BusinessException(ErrorCode.INVALID, "单次批量最多 50 个商品");
        List<Map<String, Object>> items = new ArrayList<>();
        int queued = 0, failed = 0;
        for (Long pid : unique) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("productId", String.valueOf(pid));
            try {
                Map<String, Object> task = generate(pid, options);
                item.put("status", "QUEUED");
                item.put("taskId", task.get("taskId"));
                item.put("inputVersion", task.get("inputVersion"));
                queued++;
            } catch (BusinessException e) {
                item.put("status", "FAILED");
                item.put("error", e.getMessage());
                failed++;
            }
            items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", unique.size());
        out.put("queued", queued);
        out.put("failed", failed);
        out.put("items", items);
        return out;
    }

    // ---------- 待审内容查看 / 人工编辑 ----------

    Map<String, Object> pendingDetail(long productId) {
        var rows = db.queryForList("""
            SELECT id,product_type,title,description,status,pending_title,pending_desc,pending_attrs,pending_hash,
                   content_version,approved_content_version,approved_hash,published_content_version,inbound_status
            FROM product WHERE id=? AND deleted=FALSE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("productType", p.get("product_type"));
        out.put("status", p.get("status"));
        out.put("formalTitle", p.get("title"));
        out.put("formalDescription", p.get("description"));
        out.put("pendingTitle", p.get("pending_title"));
        out.put("pendingDescription", p.get("pending_desc"));
        out.put("pendingAttrs", parseJson(p.get("pending_attrs")));
        out.put("pendingHash", p.get("pending_hash"));
        out.put("contentVersion", p.get("content_version"));
        out.put("approvedContentVersion", p.get("approved_content_version"));
        out.put("approvedHash", p.get("approved_hash"));
        out.put("publishedContentVersion", p.get("published_content_version"));
        out.put("inboundStatus", p.get("inbound_status"));
        boolean hasPending = p.get("pending_hash") != null;
        boolean approved = hasPending && p.get("approved_content_version") != null
                && ((Number) p.get("approved_content_version")).intValue() == ((Number) p.get("content_version")).intValue()
                && String.valueOf(p.get("pending_hash")).equals(String.valueOf(p.get("approved_hash")));
        out.put("contentApproved", approved);
        var pendingReview = db.queryForList("""
            SELECT id FROM ai_review_task
            WHERE product_id=? AND review_type IN ('CONTENT','MANUAL') AND result IS NULL AND invalidated=FALSE
            ORDER BY id DESC LIMIT 1
            """, productId);
        out.put("pendingReviewId", pendingReview.isEmpty() ? null : String.valueOf(pendingReview.get(0).get("id")));
        return out;
    }

    /**
     * 人工编辑待审内容（而非正式字段）：标题/描述/属性任一修改都会使内容版本 +1，
     * 旧待审与旧批准失效，并生成一条来源为 MANUAL 的新待审记录。
     */
    @Transactional
    @SuppressWarnings("unchecked")
    Map<String, Object> editPending(long productId, Map<String, Object> body) {
        var rows = db.queryForList("""
            SELECT id,product_type,title,description,pending_title,pending_desc,pending_attrs,content_version
            FROM product WHERE id=? AND deleted=FALSE FOR UPDATE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        String title = p.get("pending_title") != null ? String.valueOf(p.get("pending_title")) : String.valueOf(p.get("title"));
        String desc = p.get("pending_desc") == null ? null : String.valueOf(p.get("pending_desc"));
        Map<String, Object> prev = parseJson(p.get("pending_attrs")) instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        Map<String, Object> attrs = prev.get("attrs") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        if (body != null) {
            if (body.get("title") instanceof String s && !s.isBlank()) title = s.trim();
            if (body.get("desc") instanceof String s && !s.isBlank()) desc = s.trim();
            if (body.get("attrs") instanceof Map<?, ?> m) {
                for (var e : m.entrySet()) {
                    String k = String.valueOf(e.getKey());
                    if (e.getValue() == null || String.valueOf(e.getValue()).isBlank()) attrs.remove(k);
                    else attrs.put(k, String.valueOf(e.getValue()).trim());
                }
            }
        }
        if (desc == null || desc.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID, "待审描述为空，请先 AI 生成或同时提交描述");
        }
        validator.validateTitle(title);
        validator.validateDesc(desc);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("source", "MANUAL");
        snapshot.put("title", title);
        snapshot.put("desc", desc);
        snapshot.put("attrs", attrs);
        snapshot.put("confidences", prev.getOrDefault("confidences", Map.of()));
        snapshot.put("lowConfidenceFields", prev.getOrDefault("lowConfidenceFields", List.of()));
        snapshot.put("claims", List.of());
        snapshot.put("evidence", prev.getOrDefault("evidence", Map.of()));
        snapshot.put("candidates", prev.getOrDefault("candidates", Map.of()));
        snapshot.put("unverifiedClaims", List.of());
        snapshot.put("templateVersions", prev.getOrDefault("templateVersions", Map.of()));
        snapshot.put("usedFields", List.of("manual"));
        snapshot.put("editedAt", java.time.LocalDateTime.now().toString());
        String snapshotJson = Json.write(snapshot);
        String hash = validator.contentHash(title, desc, attrs);
        int newVersion = ((Number) p.get("content_version")).intValue() + 1;
        db.update("""
            UPDATE product SET pending_title=?, pending_desc=?, pending_attrs=?, content_version=?, pending_hash=?,
                   approved_content_version=NULL, approved_hash=NULL
            WHERE id=?
            """, title, desc, snapshotJson, newVersion, hash, productId);
        db.update("""
            UPDATE ai_review_task SET invalidated=TRUE, updated_at=NOW(3)
            WHERE product_id=? AND review_type IN ('CONTENT','MANUAL') AND invalidated=FALSE
              AND (result IS NULL OR result IN ('PASS','MODIFY'))
            """, productId);
        KeyHolder key = new GeneratedKeyHolder();
        final int version = newVersion;
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO ai_review_task(task_id,review_type,product_id,content_version,ai_snapshot)
                VALUES(NULL,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, "MANUAL");
            ps.setLong(2, productId);
            ps.setInt(3, version);
            ps.setString(4, snapshotJson);
            return ps;
        }, key);
        Map<String, Object> out = pendingDetail(productId);
        out.put("reviewId", String.valueOf(Objects.requireNonNull(key.getKey()).longValue()));
        return out;
    }

    // ---------- 模板版本对比 ----------

    /** 同一商品用指定两版模板各生成一次（人工评估用），返回对照与字数约束校验结果。 */
    Map<String, Object> compare(long productId, String scene, Integer versionA, Integer versionB) {
        if (scene == null || !SCENE_NAMES.containsKey(scene)) {
            throw new BusinessException(ErrorCode.INVALID, "scene 只支持 GOODS_TITLE_BOOK/GOODS_TITLE_CLOTHING/GOODS_DESC_BOOK/GOODS_DESC_CLOTHING/GOODS_ATTR_FILL");
        }
        if (versionA == null || versionB == null || versionA < 1 || versionB < 1) {
            throw new BusinessException(ErrorCode.INVALID, "versionA/versionB 必须为正整数");
        }
        if (versionA.equals(versionB)) throw new BusinessException(ErrorCode.INVALID, "versionA 与 versionB 不能相同");
        Map<String, Object> facts = factsService.build(productId);
        String name = SCENE_NAMES.get(scene);
        Map<String, String> vars = compareVars(scene, facts);
        Map<String, Object> schema = switch (scene) {
            case "GOODS_TITLE_BOOK", "GOODS_TITLE_CLOTHING" -> ContentSchemas.titleSchema();
            case "GOODS_DESC_BOOK", "GOODS_DESC_CLOTHING" -> ContentSchemas.descSchema();
            default -> ContentSchemas.attrSchema();
        };
        Map<String, Object> a = runCompare(scene, name, versionA, vars, schema);
        Map<String, Object> b = runCompare(scene, name, versionB, vars, schema);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("scene", scene);
        out.put("facts", facts);
        out.put("a", a);
        out.put("b", b);
        out.put("identicalOutput", Objects.equals(a.get("rawOutput"), b.get("rawOutput")));
        return out;
    }

    private Map<String, String> compareVars(String scene, Map<String, Object> facts) {
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("facts", Json.write(facts));
        if ("GOODS_ATTR_FILL".equals(scene)) {
            List<String> missing = new ArrayList<>();
            Object m = facts.get("missingAttrs");
            if (m instanceof Collection<?> c) for (Object o : c) missing.add(String.valueOf(o));
            Map<String, Object> known = new LinkedHashMap<>();
            for (String k : List.of("kind", "brand", "color", "material", "size", "gradeLabel", "flawDesc")) {
                if (facts.get(k) != null) known.put(k, facts.get(k));
            }
            Map<String, List<String>> all = dict.all();
            StringBuilder table = new StringBuilder();
            for (String k : missing) {
                List<String> vals = all.get(k);
                if (vals != null && !vals.isEmpty()) table.append(k).append("=").append(String.join("/", vals)).append("; ");
            }
            vars.put("missing", String.join(",", missing));
            vars.put("known", Json.write(known));
            vars.put("candidates", table.toString());
        }
        return vars;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> runCompare(String scene, String name, int version,
                                           Map<String, String> vars, Map<String, Object> schema) {
        PromptTemplateService.Picked picked = templates.pickVersion(scene, name, version);
        String prompt = PromptTemplateService.renderTemplate(picked.template(), vars);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("promptVersion", scene + "@v" + version);
        long start = System.currentTimeMillis();
        try {
            AiTaskContext.setTemplateVersion(scene + "@v" + version + "(compare)");
            Map<String, Object> raw = llm.chatJson(scene, new LlmClient.ChatRequest(
                    List.of(new LlmClient.ChatMessage("user", prompt)), 0.2, 1024), Map.class, schema);
            out.put("ok", true);
            out.put("output", raw);
            out.put("rawOutput", raw);
            out.put("violations", violations(scene, raw));
        } catch (Exception e) {
            out.put("ok", false);
            out.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            out.put("violations", List.of());
        } finally {
            out.put("durationMs", System.currentTimeMillis() - start);
            AiTaskContext.clear();
        }
        return out;
    }

    private List<String> violations(String scene, Map<String, Object> raw) {
        List<String> list = new ArrayList<>();
        try {
            if (scene.startsWith("GOODS_TITLE")) {
                validator.validateTitle(raw.get("title") == null ? null : String.valueOf(raw.get("title")));
            } else if (scene.startsWith("GOODS_DESC")) {
                validator.validateDesc(raw.get("desc") == null ? null : String.valueOf(raw.get("desc")));
            }
        } catch (BusinessException e) {
            list.add(e.getMessage());
        }
        return list;
    }

    private Object parseJson(Object raw) {
        if (raw == null) return null;
        JsonNode n = Json.read(String.valueOf(raw));
        if (n == null || n.isNull()) return null;
        return Json.mapper.convertValue(n, Object.class);
    }
}
