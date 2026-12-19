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
 * 图书管线步骤 5 · 建档。
 * - 未命中既有商品：写 book_isbn_master（已有则跳过）→ product(DRAFT) → book_product → book_sku（库存 0，草稿不凭空造库存）。
 * - 精确命中 DRAFT：复用既有草稿（更新标题/分类），不重复创建商品与 SKU。
 * - 精确命中 ON_SALE：只登记待审修订（ai_review_task），不新建商品。
 * - QC_BACKFILL 模式：仅把 ISBN/书名/作者回填到 recycle_item，严禁创建商品或库存。
 */
@Component
class BookDraftCreateStep implements PipelineStep {
    private final JdbcTemplate db;

    BookDraftCreateStep(JdbcTemplate db) { this.db = db; }

    @Override public String taskType() { return PipelineTypes.BOOK; }
    @Override public int order() { return 4; }
    @Override public String name() { return "DRAFT_CREATE"; }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(PipelineContext ctx) {
        String isbn = ctx.stateText("isbn");
        JsonNode master = ctx.state.get("master");
        String title = defaultTitle(ctx);
        if (ctx.isQcBackfill()) {
            qcBackfill(ctx, isbn, master, title);
            return;
        }
        String grade = ctx.stateText("grade");
        Map<String, Object> dedup = ctx.state.has("dedup") ? Json.mapper.convertValue(ctx.state.get("dedup"), Map.class) : Map.of();
        String action = String.valueOf(dedup.getOrDefault("action", "CREATE"));

        if ("REVISION".equals(action)) {
            // 已上架商品只建待审修订。
            long productId = Long.parseLong(String.valueOf(dedup.get("productId")));
            db.update("INSERT INTO ai_review_task(task_id) VALUES(?)", ctx.taskId);
            ctx.putState("reviewReason", "EXISTING_ON_SALE_REVISION");
            ctx.putState("reviewMessage", "已上架商品仅登记待审修订，人工确认后更新商品主档");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("action", "REVISION_REQUIRED");
            result.put("deduplicated", true);
            result.put("productId", String.valueOf(productId));
            result.put("productCode", dedup.get("productCode"));
            result.put("productStatus", "ON_SALE");
            result.put("revisionPending", true);
            result.put("isbn", isbn);
            result.put("title", title);
            result.put("grade", grade);
            ctx.putState("result", result);
            return;
        }

        if ("REUSE_DRAFT".equals(action)) {
            long productId = Long.parseLong(String.valueOf(dedup.get("productId")));
            Long categoryId = ctx.state.hasNonNull("categoryId") ? ctx.state.get("categoryId").asLong() : null;
            String cover = firstImage(ctx);
            db.update("""
                UPDATE product SET title=?, category_id=COALESCE(?,category_id), main_image=COALESCE(main_image,?)
                WHERE id=? AND status='DRAFT'
                """, title, categoryId, cover, productId);
            long skuId = ensureSku(productId, isbn, grade, salePrice(ctx), true);
            upsertSourceDraft(ctx, productId, null);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("action", "REUSED_DRAFT");
            result.put("deduplicated", true);
            result.put("productId", String.valueOf(productId));
            result.put("productCode", dedup.get("productCode"));
            result.put("productStatus", "DRAFT");
            result.put("skuId", String.valueOf(skuId));
            result.put("isbn", isbn);
            result.put("title", title);
            result.put("categoryId", categoryId == null ? null : String.valueOf(categoryId));
            result.put("grade", grade);
            result.put("salePrice", salePrice(ctx).toPlainString());
            result.put("stockQty", 0);
            ctx.putState("result", result);
            return;
        }

        // CREATE：全新草稿。
        long categoryId = ctx.state.hasNonNull("categoryId") ? ctx.state.get("categoryId").asLong()
                : PipelineSupport.rootCategoryId(db, "图书");
        BigDecimal price = salePrice(ctx);
        String productCode = PipelineSupport.code("AIB");
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO product(product_code,product_type,title,category_id,main_image,sale_price,stock_mode,status,source)
                VALUES(?,?,?,?,?,?,'QTY','DRAFT','AI')
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, productCode);
            ps.setString(2, "BOOK");
            ps.setString(3, title);
            ps.setLong(4, categoryId);
            ps.setString(5, firstImage(ctx));
            ps.setBigDecimal(6, price);
            return ps;
        }, key);
        long productId = Objects.requireNonNull(key.getKey()).longValue();

        db.update("INSERT INTO book_product(product_id,product_type,isbn) VALUES(?,?,?)", productId, "BOOK", isbn);
        long skuId = ensureSku(productId, isbn, grade, price, true);
        upsertSourceDraft(ctx, productId, null);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "CREATED");
        result.put("deduplicated", false);
        result.put("productId", String.valueOf(productId));
        result.put("productCode", productCode);
        result.put("productStatus", "DRAFT");
        result.put("skuId", String.valueOf(skuId));
        result.put("isbn", isbn);
        result.put("title", title);
        result.put("author", master != null && master.isObject() ? master.path("author").asText(null) : null);
        result.put("categoryId", String.valueOf(categoryId));
        result.put("grade", grade);
        result.put("salePrice", price.toPlainString());
        result.put("stockQty", 0);
        ctx.putState("result", result);
    }

    private void qcBackfill(PipelineContext ctx, String isbn, JsonNode master, String title) {
        String orderIdText = ctx.inputText("recycleOrderId");
        String itemIdText = ctx.inputText("itemId");
        long orderId, itemId;
        try {
            orderId = Long.parseLong(orderIdText);
            itemId = Long.parseLong(itemIdText);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INVALID, "QC_BACKFILL 需要 recycleOrderId 与 itemId");
        }
        String author = master != null && master.isObject() ? master.path("author").asText(null) : null;
        int n = db.update("UPDATE recycle_item SET isbn=?, title=?, author=? WHERE id=? AND recycle_order_id=?",
                isbn, title, author, itemId, orderId);
        if (n != 1) throw new BusinessException(ErrorCode.MISSING, "回收明细不存在");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("action", "QC_BACKFILL");
        result.put("recycleOrderId", String.valueOf(orderId));
        result.put("itemId", String.valueOf(itemId));
        result.put("isbn", isbn);
        result.put("title", title);
        result.put("author", author);
        result.put("inventoryCreated", false);
        ctx.putState("result", result);
    }

    private String defaultTitle(PipelineContext ctx) {
        JsonNode std = ctx.state.path("standard");
        String title = std.path("title").asText(null);
        if (title == null) {
            JsonNode master = ctx.state.path("master");
            if (master.isObject()) title = master.path("title").asText(null);
        }
        return title == null || title.isBlank() ? ("待补录图书 " + ctx.stateText("isbn")) : title;
    }

    private BigDecimal salePrice(PipelineContext ctx) {
        JsonNode master = ctx.state.path("master");
        BigDecimal listPrice = null;
        JsonNode lp = master.path("listPrice");
        if (lp.isNumber()) listPrice = lp.decimalValue();
        else if (lp.isTextual() && !lp.asText().isBlank()) {
            try { listPrice = new BigDecimal(lp.asText()); } catch (NumberFormatException ignored) {}
        }
        return PipelineSupport.draftSalePrice(listPrice);
    }

    private String firstImage(PipelineContext ctx) {
        List<String> images = ctx.imageUrls();
        return images.isEmpty() ? null : images.get(0);
    }

    /** 保证 (isbn, grade) 唯一 SKU 存在；已存在直接返回其 sku_id。 */
    private long ensureSku(long productId, String isbn, String grade, BigDecimal price, boolean createIfMissing) {
        var existing = db.queryForList("SELECT sku_id FROM book_sku WHERE isbn=? AND grade=?", isbn, grade);
        if (!existing.isEmpty()) return ((Number) existing.get(0).get("sku_id")).longValue();
        if (!createIfMissing) return 0;
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty) VALUES(?,?,?,?,0,0)
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, productId);
            ps.setString(2, isbn);
            ps.setString(3, grade);
            ps.setBigDecimal(4, price);
            return ps;
        }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    private void upsertSourceDraft(PipelineContext ctx, long productId, String itemCode) {
        db.update("""
            INSERT INTO ai_source_draft(task_type,source_key,product_id,item_code) VALUES(?,?,?,?)
            ON DUPLICATE KEY UPDATE product_id=VALUES(product_id), item_code=COALESCE(ai_source_draft.item_code,VALUES(item_code))
            """, ctx.taskType, ctx.sourceKey, productId, itemCode);
    }
}
