package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.Statement;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 服装管线步骤 4 · 一物一品建档草稿。
 * 按来源（ai_source_draft：task_type + source_key）复用 product 与 clothing_item：
 * 首次建档才分配唯一 item_code，重跑只更新属性不再分配编号；已上架商品只登记待审修订。
 */
@Component
class ClothingDraftCreateStep implements PipelineStep {
    private static final BigDecimal DEFAULT_PRICE = new BigDecimal("59.00");
    private final JdbcTemplate db;

    ClothingDraftCreateStep(JdbcTemplate db) { this.db = db; }

    @Override public String taskType() { return PipelineTypes.CLOTHING; }
    @Override public int order() { return 3; }
    @Override public String name() { return "DRAFT_CREATE"; }

    @Override
    public void execute(PipelineContext ctx) {
        Map<String, Object> attrs = ctx.state.has("attrs") && ctx.state.get("attrs").isObject()
                ? Json.mapper.convertValue(ctx.state.get("attrs"), Map.class) : Map.of();
        String grade = ctx.stateText("grade") == null ? "GOOD" : ctx.stateText("grade");
        String kind = text(attrs.get("kind"));
        String brand = text(attrs.get("brand"));
        String color = text(attrs.get("color"));
        String material = text(attrs.get("material"));
        String size = text(attrs.get("size"));
        String style = text(attrs.get("style"));
        String flawDesc = text(attrs.get("flawDesc"));
        String title = composeTitle(brand, color, kind);
        List<String> images = ctx.imageUrls();
        String imagesJson = Json.write(images);
        String cover = images.isEmpty() ? null : images.get(0);
        long categoryId = categoryForKind(kind);

        var mapped = db.queryForList("""
            SELECT d.product_id,d.item_code,p.status,p.product_code
            FROM ai_source_draft d JOIN product p ON p.id=d.product_id
            WHERE d.task_type=? AND d.source_key=?
            """, ctx.taskType, ctx.sourceKey);

        if (!mapped.isEmpty()) {
            var m = mapped.get(0);
            long productId = ((Number) m.get("product_id")).longValue();
            String status = String.valueOf(m.get("status"));
            if ("DRAFT".equals(status)) {
                // 复用草稿：更新属性，item_code 保持不变。
                db.update("""
                    UPDATE product SET title=?, category_id=?, main_image=COALESCE(main_image,?) WHERE id=?
                    """, title, categoryId, cover, productId);
                String itemCode = m.get("item_code") == null ? null : String.valueOf(m.get("item_code"));
                if (itemCode == null) {
                    var ci = db.queryForList("SELECT item_code FROM clothing_item WHERE product_id=?", productId);
                    if (!ci.isEmpty()) itemCode = String.valueOf(ci.get(0).get("item_code"));
                }
                int n = db.update("""
                    UPDATE clothing_item SET kind=?, brand=?, color=?, material=?, size=?, grade=?,
                           images=?, flaw_desc=? WHERE product_id=?
                    """, kind, brand, color, material, size, grade, imagesJson, flawDesc, productId);
                if (n != 1) throw new BusinessException(ErrorCode.INTERNAL, "服装草稿明细缺失");
                db.update("UPDATE ai_source_draft SET item_code=COALESCE(item_code,?) WHERE task_type=? AND source_key=?",
                        itemCode, ctx.taskType, ctx.sourceKey);

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("action", "REUSED_DRAFT");
                result.put("deduplicated", true);
                result.put("productId", String.valueOf(productId));
                result.put("productCode", m.get("product_code"));
                result.put("productStatus", "DRAFT");
                result.put("itemCode", itemCode);
                result.put("itemCodeReallocated", false);
                result.put("title", title);
                result.put("categoryId", String.valueOf(categoryId));
                result.put("attrs", attrs);
                result.put("grade", grade);
                ctx.putState("result", result);
                return;
            }
            // 已上架：只登记待审修订，不重复建档、不改动在售商品。
            db.update("INSERT INTO ai_review_task(task_id) VALUES(?)", ctx.taskId);
            ctx.putState("reviewReason", "EXISTING_ON_SALE_REVISION");
            ctx.putState("reviewMessage", "已上架服装仅登记待审修订，人工确认后更新商品主档");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("action", "REVISION_REQUIRED");
            result.put("deduplicated", true);
            result.put("productId", String.valueOf(productId));
            result.put("productCode", m.get("product_code"));
            result.put("productStatus", status);
            result.put("itemCode", m.get("item_code"));
            result.put("revisionPending", true);
            result.put("title", title);
            result.put("attrs", attrs);
            ctx.putState("result", result);
            return;
        }

        // 首次建档：分配唯一 product_code 与 item_code。
        String productCode = PipelineSupport.code("AIC");
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source)
                VALUES(?,?,?,?,?,?,'UNIQUE','DRAFT','AI')
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, productCode);
            ps.setString(2, "CLOTHING");
            ps.setString(3, title);
            ps.setLong(4, categoryId);
            ps.setString(5, cover);
            ps.setBigDecimal(6, DEFAULT_PRICE);
            return ps;
        }, key);
        long productId = Objects.requireNonNull(key.getKey()).longValue();
        String itemCode = allocateItemCode();
        db.update("""
            INSERT INTO clothing_item(product_id,product_type,item_code,kind,brand,color,material,size,grade,images,flaw_desc,status)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,'PENDING')
            """, productId, "CLOTHING", itemCode, kind, brand, color, material, size, grade, imagesJson, flawDesc);
        db.update("""
            INSERT INTO ai_source_draft(task_type,source_key,product_id,item_code) VALUES(?,?,?,?)
            ON DUPLICATE KEY UPDATE product_id=VALUES(product_id), item_code=COALESCE(ai_source_draft.item_code,VALUES(item_code))
            """, ctx.taskType, ctx.sourceKey, productId, itemCode);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "CREATED");
        result.put("deduplicated", false);
        result.put("productId", String.valueOf(productId));
        result.put("productCode", productCode);
        result.put("productStatus", "DRAFT");
        result.put("itemCode", itemCode);
        result.put("itemCodeReallocated", true);
        result.put("title", title);
        result.put("categoryId", String.valueOf(categoryId));
        result.put("attrs", attrs);
        result.put("grade", grade);
        result.put("salePrice", DEFAULT_PRICE.toPlainString());
        ctx.putState("result", result);
    }

    private String allocateItemCode() {
        for (int i = 0; i < 5; i++) {
            String code = PipelineSupport.code("AI");
            Integer exists = db.queryForObject("SELECT COUNT(*) FROM clothing_item WHERE item_code=?", Integer.class, code);
            if (exists == null || exists == 0) return code;
        }
        throw new BusinessException(ErrorCode.INTERNAL, "item_code 分配失败");
    }

    private long categoryForKind(String kind) {
        long clothesRoot = PipelineSupport.rootCategoryId(db, "服装");
        if (kind == null) return clothesRoot;
        var rows = db.queryForList("SELECT id FROM category WHERE parent_id=? AND name=? ORDER BY id LIMIT 1", clothesRoot, kind);
        return rows.isEmpty() ? clothesRoot : ((Number) rows.get(0).get("id")).longValue();
    }

    private String composeTitle(String brand, String color, String kind) {
        String t = String.join(" ", Arrays.asList(brand, color, kind).stream().filter(Objects::nonNull).toList());
        t = PipelineSupport.normalizeText(t);
        if (t == null) t = "待补录服装";
        return t.length() > 150 ? t.substring(0, 150) : t;
    }

    private String text(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }
}
