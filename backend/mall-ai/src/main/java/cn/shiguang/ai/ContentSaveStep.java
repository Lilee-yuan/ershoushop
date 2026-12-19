package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Statement;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 内容生成管线步骤 4 · 保存待审内容（不覆盖正式字段）。
 * - 识别未核实主张（赠品/奖项/版本/笔记签名/材质）写入快照；
 * - product.content_version+1，pending_title/pending_desc/pending_attrs/pending_hash 写入最终建议；
 * - 旧版待审与旧批准全部失效（invalidated=TRUE），生成新的待审记录（ai_review_task.review_type=CONTENT）；
 * - 正式 title/description/clothing_item 属性保持不变，只有审核通过并显式发布才覆盖。
 */
@Component
class ContentSaveStep implements PipelineStep {
    private final JdbcTemplate db;
    private final ContentValidator validator;

    ContentSaveStep(JdbcTemplate db, ContentValidator validator) {
        this.db = db;
        this.validator = validator;
    }

    @Override public String taskType() { return PipelineTypes.CONTENT; }
    @Override public int order() { return 4; }
    @Override public String name() { return "CONTENT_SAVE"; }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(PipelineContext ctx) {
        Map<String, Object> titleResult = asMap(ctx.state.get("titleResult"));
        Map<String, Object> descResult = asMap(ctx.state.get("descResult"));
        Map<String, Object> attrResult = asMap(ctx.state.get("attrResult"));
        String type = ctx.stateText("productType");
        long pid;
        try { pid = Long.parseLong(ctx.stateText("productId")); }
        catch (Exception e) { throw new BusinessException(ErrorCode.INVALID, "productId 非法"); }

        String title = String.valueOf(titleResult.get("title"));
        String desc = String.valueOf(descResult.get("desc"));
        Map<String, Object> filled = attrResult.get("filled") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();

        JsonNode facts = ctx.state.path("facts");
        String material = ContentFactsService.txt(facts, "material");
        String verified = ContentFactsService.txt(facts, "verifiedText");
        List<Map<String, String>> unverified = validator.unverifiedClaims(type, title, desc, material, verified);

        List<Object> claims = new ArrayList<>();
        collect(claims, titleResult.get("claims"));
        collect(claims, descResult.get("claims"));
        for (var e : filled.entrySet()) claims.add(Map.of("type", "MATERIAL", "text", String.valueOf(e.getValue())));
        List<String> usedFields = new ArrayList<>();
        for (String v : ContentValidator.stringList(Json.valueToTree(titleResult.get("usedFields")))) usedFields.add(v);
        for (String v : ContentValidator.stringList(Json.valueToTree(descResult.get("usedFields"))))
            if (!usedFields.contains(v)) usedFields.add(v);

        Map<String, Object> templateVersions = new LinkedHashMap<>();
        templateVersions.put("title", titleResult.get("promptVersion"));
        templateVersions.put("desc", descResult.get("promptVersion"));
        templateVersions.put("attr", attrResult.get("promptVersion"));

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("source", "AI");
        snapshot.put("title", title);
        snapshot.put("desc", desc);
        snapshot.put("attrs", filled);
        snapshot.put("confidences", attrResult.get("confidences"));
        snapshot.put("lowConfidenceFields", attrResult.get("lowConfidenceFields"));
        snapshot.put("candidates", attrResult.get("candidates"));
        snapshot.put("evidence", attrResult.get("evidence"));
        snapshot.put("claims", claims);
        snapshot.put("unverifiedClaims", unverified);
        snapshot.put("usedFields", usedFields);
        snapshot.put("templateVersions", templateVersions);
        snapshot.put("generatedAt", java.time.LocalDateTime.now().toString());
        String snapshotJson = Json.write(snapshot);
        String hash = validator.contentHash(title, desc, filled);

        Integer cur = db.queryForObject("SELECT content_version FROM product WHERE id=? AND deleted=FALSE", Integer.class, pid);
        if (cur == null) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        int newVersion = cur + 1;
        db.update("""
            UPDATE product SET pending_title=?, pending_desc=?, pending_attrs=?, content_version=?, pending_hash=?,
                   approved_content_version=NULL, approved_hash=NULL
            WHERE id=?
            """, title, desc, snapshotJson, newVersion, hash, pid);
        // 重新生成：旧版待审与旧批准一并失效。
        db.update("""
            UPDATE ai_review_task SET invalidated=TRUE, updated_at=NOW(3)
            WHERE product_id=? AND review_type IN ('CONTENT','MANUAL') AND invalidated=FALSE
              AND (result IS NULL OR result IN ('PASS','MODIFY'))
            """, pid);
        KeyHolder key = new GeneratedKeyHolder();
        final int version = newVersion;
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO ai_review_task(task_id,review_type,product_id,content_version,ai_snapshot)
                VALUES(?,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, ctx.taskId);
            ps.setString(2, "CONTENT");
            ps.setLong(3, pid);
            ps.setInt(4, version);
            ps.setString(5, snapshotJson);
            return ps;
        }, key);
        long reviewId = Objects.requireNonNull(key.getKey()).longValue();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "CONTENT_PENDING_REVIEW");
        result.put("productId", String.valueOf(pid));
        result.put("productType", type);
        result.put("contentVersion", newVersion);
        result.put("title", title);
        result.put("desc", desc);
        result.put("attrs", filled);
        result.put("confidences", attrResult.get("confidences"));
        result.put("lowConfidenceFields", attrResult.get("lowConfidenceFields"));
        result.put("unverifiedClaims", unverified);
        result.put("claims", claims);
        result.put("reviewId", String.valueOf(reviewId));
        result.put("pendingHash", hash);
        result.put("templateVersions", templateVersions);
        ctx.putState("result", result);
    }

    private static void collect(List<Object> target, Object value) {
        if (value instanceof Collection<?> c) target.addAll(c);
    }

    private static Map<String, Object> asMap(JsonNode n) {
        if (n == null || !n.isObject()) return new LinkedHashMap<>();
        return Json.mapper.convertValue(n, Map.class);
    }
}
