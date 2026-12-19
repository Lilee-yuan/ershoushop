package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阶段九 · 人工审核工作台。
 * 待审来源两类：
 *   1) PIPELINE：阶段八商品数据管线的低置信 REVIEW / 已上架修订（ai_task.status=REVIEW 或待审修订行）；
 *   2) CONTENT / MANUAL：阶段九 AI 内容生成待确认与人工编辑送审。
 * 三种结论：PASS（通过）/ MODIFY（修改后通过）/ REJECT（驳回）。
 * - 结论绑定内容版本与最终内容摘要（final_hash），旧版审核、已失效记录不可再处理；
 * - 批准只保留待发布版本（product.approved_*），正式字段仅在显式发布时覆盖；
 * - 记录审核人、结论、修正内容、耗时（duration_ms），供统计接口计算通过率/修正率/采纳率/平均耗时。
 */
@Service
class ContentReviewService {
    private final JdbcTemplate db;
    private final AiTaskPipeline pipeline;
    private final ContentValidator validator;
    private final ContentFactsService factsService;

    ContentReviewService(JdbcTemplate db, AiTaskPipeline pipeline, ContentValidator validator,
                         ContentFactsService factsService) {
        this.db = db;
        this.pipeline = pipeline;
        this.validator = validator;
        this.factsService = factsService;
    }

    // ---------- 待审列表 ----------

    List<Map<String, Object>> workbench(String source, int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw new BusinessException(ErrorCode.INVALID);
        StringBuilder sql = new StringBuilder("""
            SELECT r.id AS review_id, r.review_type, r.task_id, r.product_id, r.content_version, r.ai_snapshot,
                   r.created_at, r.updated_at,
                   t.task_type, t.source_key, t.status AS task_status, t.input_version, t.output_json, t.error_message
            FROM ai_review_task r LEFT JOIN ai_task t ON t.id=r.task_id
            WHERE r.result IS NULL AND r.invalidated=FALSE
            """);
        List<Object> args = new ArrayList<>();
        if (source != null && !source.isBlank()) {
            String s = source.trim().toUpperCase(Locale.ROOT);
            if ("PIPELINE".equals(s)) sql.append(" AND r.review_type='PIPELINE'");
            else if ("CONTENT".equals(s)) sql.append(" AND r.review_type IN ('CONTENT','MANUAL')");
            else throw new BusinessException(ErrorCode.INVALID, "source 只允许 PIPELINE/CONTENT");
        }
        sql.append(" ORDER BY r.id DESC LIMIT ? OFFSET ?");
        args.add(size);
        args.add((page - 1) * size);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : db.queryForList(sql.toString(), args.toArray())) out.add(toItem(r));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toItem(Map<String, Object> r) {
        String reviewType = String.valueOf(r.get("review_type"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reviewId", String.valueOf(r.get("review_id")));
        m.put("reviewType", reviewType);
        m.put("source", "PIPELINE".equals(reviewType) ? "PIPELINE_REVIEW" : "AI_CONTENT");
        m.put("taskId", r.get("task_id") == null ? null : String.valueOf(r.get("task_id")));
        m.put("taskType", r.get("task_type"));
        m.put("taskStatus", r.get("task_status"));
        m.put("sourceKey", r.get("source_key"));
        m.put("contentVersion", r.get("content_version"));
        m.put("createdAt", String.valueOf(r.get("created_at")));
        m.put("pendingMs", pendingMs(r.get("created_at")));

        if ("PIPELINE".equals(reviewType)) {
            JsonNode output = Json.read(r.get("output_json") == null ? null : String.valueOf(r.get("output_json")));
            JsonNode state = output == null ? null : output.get("state");
            String reason = state == null ? null : state.path("reviewReason").asText(null);
            m.put("reviewReason", reason);
            m.put("reviewMessage", state == null ? null : state.path("reviewMessage").asText(null));
            m.put("lowConfidenceFields", state == null ? null : state.get("lowConfidenceFields"));
            m.put("reviewData", state == null ? null : state.get("reviewData"));
            String productId = output == null ? null : output.path("result").path("productId").asText(null);
            if ((productId == null || productId.isBlank()) && r.get("product_id") != null) {
                productId = String.valueOf(r.get("product_id"));
            }
            m.put("productId", productId);
            m.put("confidence", state == null ? null : state.get("confidences"));
            Map<String, Object> original = productFormal(productId);
            m.put("original", original);
            Map<String, Object> ai = new LinkedHashMap<>();
            if (original != null) ai.put("title", original.get("title"));
            if (state != null) {
                ai.put("attrs", state.get("rawAttrs") != null ? state.get("rawAttrs") : state.get("attrs"));
                ai.put("reviewData", state.get("reviewData"));
            }
            m.put("ai", ai);
            m.put("diffs", diffs(original, ai));
        } else {
            long productId = ((Number) r.get("product_id")).longValue();
            m.put("productId", String.valueOf(productId));
            Map<String, Object> snapshot = parseMap(r.get("ai_snapshot"));
            m.put("ai", snapshot);
            m.put("confidence", snapshot.getOrDefault("confidences", Map.of()));
            m.put("lowConfidenceFields", snapshot.getOrDefault("lowConfidenceFields", List.of()));
            m.put("unverifiedClaims", snapshot.getOrDefault("unverifiedClaims", List.of()));
            m.put("templateVersions", snapshot.getOrDefault("templateVersions", Map.of()));
            Map<String, Object> original = productFormal(String.valueOf(productId));
            m.put("original", original);
            m.put("diffs", diffs(original, snapshot));
        }
        return m;
    }

    /** 商品当前正式字段（未发布前保持原值，用于待审对照与差异高亮）。 */
    @SuppressWarnings("unchecked")
    Map<String, Object> productFormal(String productId) {
        if (productId == null || productId.isBlank()) return null;
        long pid;
        try { pid = Long.parseLong(productId); } catch (NumberFormatException e) { return null; }
        var rows = db.queryForList("""
            SELECT product_type,title,sub_title,description,status FROM product WHERE id=? AND deleted=FALSE
            """, pid);
        if (rows.isEmpty()) return null;
        var p = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(pid));
        out.put("productType", p.get("product_type"));
        out.put("status", p.get("status"));
        out.put("title", p.get("title"));
        out.put("subTitle", p.get("sub_title"));
        out.put("desc", p.get("description"));
        Map<String, Object> attrs = new LinkedHashMap<>();
        if ("CLOTHING".equals(String.valueOf(p.get("product_type")))) {
            var c = db.queryForList("""
                SELECT kind,brand,color,material,size,grade,flaw_desc FROM clothing_item WHERE product_id=? LIMIT 1
                """, pid);
            if (!c.isEmpty()) {
                var cc = c.get(0);
                putIfPresent(attrs, "kind", cc.get("kind"));
                putIfPresent(attrs, "brand", cc.get("brand"));
                putIfPresent(attrs, "color", cc.get("color"));
                putIfPresent(attrs, "material", cc.get("material"));
                putIfPresent(attrs, "size", cc.get("size"));
                out.put("grade", cc.get("grade"));
                out.put("flawDesc", cc.get("flaw_desc"));
            }
            out.put("attrs", attrs);
        } else {
            out.put("attrs", attrs);
        }
        return out;
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null && !String.valueOf(value).isBlank()) target.put(key, String.valueOf(value));
    }

    /** 差异高亮：title / desc / attrs.* 逐字段对照（original=正式字段，ai=AI 建议）。 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> diffs(Map<String, Object> original, Map<String, Object> suggestion) {
        List<Map<String, Object>> diffs = new ArrayList<>();
        if (suggestion == null) return diffs;
        Map<String, Object> orig = original == null ? Map.of() : original;
        if (suggestion.get("title") != null) {
            addDiff(diffs, "title", orig.get("title"), suggestion.get("title"));
        }
        if (suggestion.get("desc") != null) {
            addDiff(diffs, "desc", orig.get("desc"), suggestion.get("desc"));
        }
        Object suggAttrs = suggestion.get("attrs");
        if (suggAttrs instanceof Map<?, ?> sa) {
            Map<String, Object> origAttrs = orig.get("attrs") instanceof Map<?, ?> oa
                    ? (Map<String, Object>) oa : Map.of();
            for (var e : sa.entrySet()) {
                addDiff(diffs, "attrs." + e.getKey(), origAttrs.get(e.getKey()), e.getValue());
            }
        }
        return diffs;
    }

    private static void addDiff(List<Map<String, Object>> diffs, String field, Object original, Object ai) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("field", field);
        d.put("original", original);
        d.put("ai", ai);
        d.put("changed", !Objects.equals(original, ai));
        diffs.add(d);
    }

    private long pendingMs(Object createdAt) {
        if (createdAt == null) return 0;
        try {
            java.sql.Timestamp ts = createdAt instanceof java.sql.Timestamp t ? t
                    : java.sql.Timestamp.valueOf(String.valueOf(createdAt).replace('T', ' '));
            return Math.max(0, System.currentTimeMillis() - ts.getTime());
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- 审核结论 ----------

    @Transactional
    @SuppressWarnings("unchecked")
    Map<String, Object> decide(long reviewId, String result, Map<String, Object> correctedData, long reviewerId) {
        String r = result == null ? "" : result.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PASS", "MODIFY", "REJECT").contains(r)) {
            throw new BusinessException(ErrorCode.INVALID, "result 只允许 PASS/MODIFY/REJECT");
        }
        var rows = db.queryForList("""
            SELECT id,review_type,task_id,product_id,content_version,ai_snapshot,result,invalidated
            FROM ai_review_task WHERE id=? FOR UPDATE
            """, reviewId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "审核记录不存在");
        var row = rows.get(0);
        if (row.get("result") != null) throw new BusinessException(ErrorCode.CONFLICT, "该审核已出结论，不能重复处理");
        if (asBool(row.get("invalidated"))) {
            throw new BusinessException(ErrorCode.CONFLICT, "该待审已失效（内容已重新生成或编辑），请审核最新版本");
        }
        String reviewType = String.valueOf(row.get("review_type"));
        if ("PIPELINE".equals(reviewType)) {
            long taskId = ((Number) row.get("task_id")).longValue();
            Map<String, Object> detail = pipeline.resolve(taskId, r, correctedData, reviewerId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reviewId", String.valueOf(reviewId));
            out.put("reviewType", reviewType);
            out.put("source", "PIPELINE_REVIEW");
            out.put("result", r);
            out.put("taskId", String.valueOf(taskId));
            out.put("task", detail);
            return out;
        }

        long productId = ((Number) row.get("product_id")).longValue();
        int reviewVersion = ((Number) row.get("content_version")).intValue();
        var prows = db.queryForList("""
            SELECT id,product_type,title,description,pending_title,pending_desc,pending_attrs,pending_hash,content_version
            FROM product WHERE id=? AND deleted=FALSE FOR UPDATE
            """, productId);
        if (prows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = prows.get(0);
        int curVersion = ((Number) p.get("content_version")).intValue();
        if (curVersion != reviewVersion) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "旧版审核已失效：当前内容版本 v" + curVersion + "，该审核针对 v" + reviewVersion + "，请审核最新版本");
        }
        String correctedJson = correctedData == null || correctedData.isEmpty() ? null : Json.write(correctedData);
        long durationMs = pendingMsOfReview(reviewId);

        if ("REJECT".equals(r)) {
            db.update("""
                UPDATE ai_review_task SET result='REJECT', corrected_data=?, reviewer_id=?, decided_at=NOW(3), duration_ms=?
                WHERE id=?
                """, correctedJson, reviewerId, durationMs, reviewId);
            // 驳回：清空待审内容，正式字段保持不变，商品保持未上架状态。
            db.update("""
                UPDATE product SET pending_title=NULL, pending_desc=NULL, pending_attrs=NULL, pending_hash=NULL,
                       approved_content_version=NULL, approved_hash=NULL WHERE id=?
                """, productId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("reviewId", String.valueOf(reviewId));
            out.put("reviewType", reviewType);
            out.put("productId", String.valueOf(productId));
            out.put("result", "REJECT");
            out.put("contentVersion", curVersion);
            out.put("approved", false);
            out.put("reviewerId", String.valueOf(reviewerId));
            out.put("durationMs", durationMs);
            return out;
        }

        // PASS / MODIFY：以送审快照为基础合并修正内容，重新做字数与主张核实校验。
        Map<String, Object> aiSnapshot = parseMap(row.get("ai_snapshot"));
        String title = str(aiSnapshot.get("title"));
        String desc = str(aiSnapshot.get("desc"));
        Map<String, Object> aiAttrs = aiSnapshot.get("attrs") instanceof Map<?, ?> am
                ? new LinkedHashMap<>((Map<String, Object>) am) : new LinkedHashMap<>();
        Map<String, Object> attrs = new LinkedHashMap<>(aiAttrs);
        List<String> modifiedFields = new ArrayList<>();
        if ("MODIFY".equals(r)) {
            if (correctedData != null) {
                if (correctedData.get("title") != null && !String.valueOf(correctedData.get("title")).isBlank()) {
                    String newTitle = String.valueOf(correctedData.get("title")).trim();
                    if (!Objects.equals(newTitle, title)) { title = newTitle; modifiedFields.add("title"); }
                }
                if (correctedData.get("desc") != null && !String.valueOf(correctedData.get("desc")).isBlank()) {
                    String newDesc = String.valueOf(correctedData.get("desc")).trim();
                    if (!Objects.equals(newDesc, desc)) { desc = newDesc; modifiedFields.add("desc"); }
                }
                if (correctedData.get("attrs") instanceof Map<?, ?> cm) {
                    for (var e : cm.entrySet()) {
                        String k = String.valueOf(e.getKey());
                        Object v = e.getValue();
                        String newVal = v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v).trim();
                        Object oldVal = attrs.get(k);
                        if (newVal == null) {
                            if (oldVal != null) { attrs.remove(k); modifiedFields.add("attrs." + k); }
                        } else if (!Objects.equals(newVal, oldVal)) {
                            attrs.put(k, newVal);
                            modifiedFields.add("attrs." + k);
                        }
                    }
                }
            }
        }
        validator.validateTitle(title);
        validator.validateDesc(desc);

        // 未核实主张拦截：赠品/奖项/版本/笔记签名/材质必须能在已核实信息中找到依据。
        Map<String, Object> facts = factsService.build(productId);
        String productType = str(facts.get("productType"));
        List<Map<String, String>> unverified = validator.unverifiedClaims(
                productType, title, desc, str(facts.get("material")), str(facts.get("verifiedText")));
        if (!unverified.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID,
                    "存在未核实信息，不能通过：请 MODIFY 修正描述，或先核实主数据后再审核（" + describeClaims(unverified) + "）");
        }

        Map<String, Object> finalSnapshot = new LinkedHashMap<>(aiSnapshot);
        finalSnapshot.put("title", title);
        finalSnapshot.put("desc", desc);
        finalSnapshot.put("attrs", attrs);
        finalSnapshot.put("finalSource", r);
        finalSnapshot.put("modifiedFields", modifiedFields);
        finalSnapshot.put("unverifiedClaims", List.of());
        finalSnapshot.put("reviewedAt", java.time.LocalDateTime.now().toString());
        String hash = validator.contentHash(title, desc, attrs);

        db.update("""
            UPDATE ai_review_task SET result=?, corrected_data=?, final_snapshot=?, final_hash=?,
                   reviewer_id=?, decided_at=NOW(3), duration_ms=?
            WHERE id=?
            """, r, correctedJson, Json.write(finalSnapshot), hash, reviewerId, durationMs, reviewId);
        // 批准只保留待发布版本（pending_*），正式字段保持不变。
        db.update("""
            UPDATE product SET pending_title=?, pending_desc=?, pending_attrs=?, pending_hash=?,
                   approved_content_version=?, approved_hash=? WHERE id=?
            """, title, desc, Json.write(finalSnapshot), hash, curVersion, hash, productId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reviewId", String.valueOf(reviewId));
        out.put("reviewType", reviewType);
        out.put("productId", String.valueOf(productId));
        out.put("result", r);
        out.put("contentVersion", curVersion);
        out.put("approved", true);
        out.put("finalHash", hash);
        out.put("modifiedFields", modifiedFields);
        out.put("reviewerId", String.valueOf(reviewerId));
        out.put("durationMs", durationMs);
        out.put("finalSnapshot", finalSnapshot);
        return out;
    }

    private long pendingMsOfReview(long reviewId) {
        try {
            Long ms = db.queryForObject(
                    "SELECT GREATEST(TIMESTAMPDIFF(MICROSECOND, created_at, NOW(3)) DIV 1000, 0) FROM ai_review_task WHERE id=?",
                    Long.class, reviewId);
            return ms == null ? 0 : ms;
        } catch (RuntimeException e) {
            // 耗时统计只用于审核效率报表，查询异常不影响审核结论。
            return 0;
        }
    }

    private static String describeClaims(List<Map<String, String>> claims) {
        List<String> parts = new ArrayList<>();
        for (var c : claims) parts.add(label(c.get("type")) + "「" + c.get("text") + "」");
        return String.join("、", parts);
    }

    static String label(String type) {
        if (type == null) return "未核实";
        return switch (type) {
            case "GIFT" -> "赠品";
            case "AWARD" -> "奖项";
            case "EDITION" -> "版本";
            case "NOTE" -> "笔记/签名/附件";
            case "MATERIAL" -> "材质";
            default -> type;
        };
    }

    // ---------- 审核效率统计 ----------

    /**
     * 统计口径（均只统计未失效记录）：
     * - 审核通过率 = (PASS + MODIFY) / 已出结论数；
     * - 人工修正率 = MODIFY / 已出结论数；
     * - AI 建议采纳率 = 按字段（title/desc/attrs.*）对比 AI 快照与最终快照一致的字段数 / 可比字段数；
     * - 平均审核耗时 = 已出结论记录的 duration_ms 平均值（从进入待审到出结论）。
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> stats() {
        long pending = count("SELECT COUNT(*) FROM ai_review_task WHERE result IS NULL AND invalidated=FALSE");
        long decided = count("SELECT COUNT(*) FROM ai_review_task WHERE result IS NOT NULL AND invalidated=FALSE");
        long pass = count("SELECT COUNT(*) FROM ai_review_task WHERE result='PASS' AND invalidated=FALSE");
        long modify = count("SELECT COUNT(*) FROM ai_review_task WHERE result='MODIFY' AND invalidated=FALSE");
        long reject = count("SELECT COUNT(*) FROM ai_review_task WHERE result='REJECT' AND invalidated=FALSE");
        long approved = pass + modify;

        long comparedFields = 0, adoptedFields = 0, comparedRows = 0;
        for (var row : db.queryForList("""
                SELECT ai_snapshot, final_snapshot FROM ai_review_task
                WHERE result IN ('PASS','MODIFY') AND invalidated=FALSE
                  AND ai_snapshot IS NOT NULL AND final_snapshot IS NOT NULL
                """)) {
            Map<String, Object> ai = parseMap(row.get("ai_snapshot"));
            Map<String, Object> fin = parseMap(row.get("final_snapshot"));
            if (ai.isEmpty() || fin.isEmpty()) continue;
            comparedRows++;
            if (ai.get("title") != null || fin.get("title") != null) {
                comparedFields++;
                if (Objects.equals(ai.get("title"), fin.get("title"))) adoptedFields++;
            }
            if (ai.get("desc") != null || fin.get("desc") != null) {
                comparedFields++;
                if (Objects.equals(ai.get("desc"), fin.get("desc"))) adoptedFields++;
            }
            Map<String, Object> aiAttrs = ai.get("attrs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            Map<String, Object> finAttrs = fin.get("attrs") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            for (String key : aiAttrs.keySet()) {
                comparedFields++;
                if (Objects.equals(aiAttrs.get(key), finAttrs.get(key))) adoptedFields++;
            }
        }
        Long avg = db.queryForObject("""
            SELECT CAST(COALESCE(AVG(duration_ms),0) AS SIGNED) FROM ai_review_task
            WHERE result IS NOT NULL AND invalidated=FALSE AND duration_ms IS NOT NULL
            """, Long.class);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pending", pending);
        out.put("decided", decided);
        out.put("pass", pass);
        out.put("modify", modify);
        out.put("reject", reject);
        out.put("approved", approved);
        out.put("passRate", ratio(approved, decided));
        out.put("modifyRate", ratio(modify, decided));
        out.put("rejectRate", ratio(reject, decided));
        out.put("adoptRate", ratio(adoptedFields, comparedFields));
        out.put("adoptRows", comparedRows);
        out.put("fieldsCompared", comparedFields);
        out.put("fieldsAdopted", adoptedFields);
        out.put("avgReviewMs", avg == null ? 0 : avg);
        out.put("formulas", Map.of(
                "passRate", "(PASS+MODIFY)/decided",
                "modifyRate", "MODIFY/decided",
                "adoptRate", "字段级：最终内容与 AI 快照一致的字段数/可比字段数（title、desc、attrs.*）",
                "avgReviewMs", "已出结论记录的平均审核耗时（进入待审到出结论）"));
        return out;
    }

    private long count(String sql) {
        Long n = db.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }

    private static String ratio(long numerator, long denominator) {
        if (denominator <= 0) return "0.0000";
        return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP).toPlainString();
    }

    // ---------- 工具 ----------

    private static boolean asBool(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return !"0".equals(String.valueOf(o)) && !"false".equalsIgnoreCase(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseMap(Object raw) {
        if (raw == null) return new LinkedHashMap<>();
        JsonNode n = Json.read(String.valueOf(raw));
        if (n == null || !n.isObject()) return new LinkedHashMap<>();
        return Json.mapper.convertValue(n, Map.class);
    }
}
