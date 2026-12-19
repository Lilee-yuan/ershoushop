package cn.shiguang.ai;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 图书管线步骤 4 · 校验并去重。
 * 校验 ISBN-13 校验位；确认品相（人工修正 > 输入 selfGrade），品相未知进 REVIEW。
 * 精确匹配既有 book_product：DRAFT → 复用草稿；ON_SALE → 只建待审修订（不重复建档）。未命中 → 新建草稿。
 */
@Component
class BookValidateDedupStep implements PipelineStep {
    static final List<String> GRADES = List.of("NEW", "LIKE_NEW", "GOOD", "ACCEPTABLE");
    private final JdbcTemplate db;

    BookValidateDedupStep(JdbcTemplate db) { this.db = db; }

    @Override public String taskType() { return PipelineTypes.BOOK; }
    @Override public int order() { return 3; }
    @Override public String name() { return "VALIDATE_DEDUP"; }

    @Override
    public void execute(PipelineContext ctx) {
        String isbn = ctx.stateText("isbn");
        if (!IsbnUtils.validIsbn13(isbn)) {
            throw new ReviewException("INVALID_ISBN", "ISBN 校验位不合法：" + isbn, Map.of());
        }
        ctx.putState("isbn", isbn);

        if (!ctx.isQcBackfill()) {
            String grade = ctx.corrected("grade");
            if (grade == null) grade = ctx.inputText("selfGrade");
            if (grade != null) grade = grade.trim().toUpperCase(Locale.ROOT);
            if (grade == null || !GRADES.contains(grade)) {
                ctx.putState("grade", null);
                String submitted = ctx.inputText("selfGrade");
                throw new ReviewException("GRADE_UNKNOWN", "品相未知或不在允许范围，请人工确认品相",
                        Map.of("allowedGrades", GRADES, "selfGrade", submitted == null ? "" : submitted));
            }
            ctx.putState("grade", grade);
        }

        // 精确匹配既有商品（去重）。
        var rows = db.queryForList("""
            SELECT p.id,p.product_code,p.status,p.title
            FROM book_product bp JOIN product p ON p.id=bp.product_id WHERE bp.isbn=?
            """, isbn);
        Map<String, Object> dedup = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            dedup.put("action", "CREATE");
        } else {
            var r = rows.get(0);
            dedup.put("productId", String.valueOf(r.get("id")));
            dedup.put("productCode", r.get("product_code"));
            dedup.put("productStatus", r.get("status"));
            dedup.put("action", "ON_SALE".equals(String.valueOf(r.get("status"))) ? "REVISION" : "REUSE_DRAFT");
        }
        ctx.putState("dedup", dedup);
    }
}
