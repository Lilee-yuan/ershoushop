package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 定价数据底座：定价对象因子采集（现价/成本批次/库龄/销量/同款同类历史净成交/市场参考价）、
 * 行情适配器调用。成本出库与未发货退款恢复由 StockCostLedger 处理。
 * 净成交口径：订单状态 PAID/SHIPPED/COMPLETED，剔除已成功退款（退货）订单与测试数据（TEST 前缀订单/商品）。
 */
@Service
class PricingFactorService {
    private final JdbcTemplate db;
    private final MarketPriceService marketPriceService;

    PricingFactorService(JdbcTemplate db, MarketPriceService marketPriceService) {
        this.db = db;
        this.marketPriceService = marketPriceService;
    }

    record CostInfo(BigDecimal unitCost, int qty, LocalDate oldestInbound) {}

    record ObjectRef(String productType, long productId, Long skuId) {}

    record PricingObject(String productType, long productId, Long skuId, String itemCode, String grade,
                         String isbn, Long categoryId, String title, String productCode,
                         BigDecimal currentPrice, BigDecimal listPrice, BigDecimal marketPrice,
                         BigDecimal unitCost, int costQty, LocalDate oldestInbound, int ageDays,
                         int stockQty, int sales30d, int sales90d, List<BigDecimal> historyPrices,
                         BigDecimal dealAvg90d, int dealSamples90d, BigDecimal dayOpenPrice) {
        PricingEngine.Input toInput() {
            return new PricingEngine.Input(productType, grade, currentPrice, unitCost, marketPrice,
                    stockQty, ageDays, sales30d, sales90d, historyPrices, dayOpenPrice);
        }
    }

    // ---------- 定价对象加载 ----------

    PricingObject load(String productType, long productId, Long skuId, LocalDate businessDate, boolean withDayOpen) {
        Map<String, Object> p = productRow(productId);
        String type = productType == null ? String.valueOf(p.get("product_type")) : productType;
        BigDecimal currentPrice;
        BigDecimal listPrice = null;
        BigDecimal marketPrice;
        BigDecimal unitCost;
        int costQty;
        LocalDate oldest;
        int ageDays;
        int stockQty;
        int sales30d, sales90d, dealSamples;
        BigDecimal dealAvg;
        List<BigDecimal> history;
        String grade, isbn = null, itemCode = null, title = str(p.get("title"));
        Long categoryId = p.get("category_id") == null ? null : ((Number) p.get("category_id")).longValue();
        Long effectiveSku = null;

        LocalDate today = businessDate == null ? LocalDate.now() : businessDate;
        LocalDateTime from90 = today.minusDays(89).atStartOfDay();
        LocalDateTime to = today.plusDays(1).atStartOfDay();
        LocalDateTime from30 = today.minusDays(29).atStartOfDay();

        if ("BOOK".equals(type)) {
            if (skuId == null) throw new BusinessException(ErrorCode.INVALID, "图书定价必须指定 skuId");
            List<Map<String, Object>> skus = db.queryForList(
                "SELECT sku_id,product_id,isbn,grade,sale_price,stock_qty,locked_qty FROM book_sku WHERE product_id=? AND sku_id=?",
                productId, skuId);
            if (skus.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "图书 SKU 不存在");
            Map<String, Object> s = skus.get(0);
            effectiveSku = ((Number) s.get("sku_id")).longValue();
            grade = String.valueOf(s.get("grade"));
            isbn = String.valueOf(s.get("isbn"));
            currentPrice = dec(s.get("sale_price"));
            stockQty = PricingPolicyService.num(s.get("stock_qty")) + PricingPolicyService.num(s.get("locked_qty"));
            List<Map<String, Object>> masters = db.queryForList("SELECT list_price FROM book_isbn_master WHERE isbn=?", isbn);
            if (!masters.isEmpty()) listPrice = dec(masters.get(0).get("list_price"));
            CostInfo ci = cost(batchRows(productId, effectiveSku));
            unitCost = ci.unitCost();
            costQty = ci.qty();
            oldest = ci.oldestInbound();
            List<Map<String, Object>> deals = deals("BOOK", isbn, grade, null, from90, to);
            SalesStats st = stats(deals, from30);
            sales30d = st.sales30;
            sales90d = st.sales90;
            dealSamples = deals.size();
            dealAvg = st.avg;
            history = st.prices;
            marketPrice = marketPriceService.referencePrice("BOOK", isbn, listPrice, currentPrice);
        } else if ("CLOTHING".equals(type)) {
            List<Map<String, Object>> items = db.queryForList(
                "SELECT item_code,grade,status FROM clothing_item WHERE product_id=?", productId);
            if (items.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "服装单品不存在");
            Map<String, Object> it = items.get(0);
            itemCode = String.valueOf(it.get("item_code"));
            grade = it.get("grade") == null ? "GOOD" : String.valueOf(it.get("grade"));
            currentPrice = dec(p.get("sale_price"));
            String status = String.valueOf(it.get("status"));
            stockQty = ("IN_STOCK".equals(status) || "LOCKED".equals(status)) ? 1 : 0;
            CostInfo ci = cost(batchRows(productId, null));
            unitCost = ci.unitCost();
            costQty = ci.qty();
            oldest = ci.oldestInbound();
            List<Map<String, Object>> deals = deals("CLOTHING", null, grade, categoryId, from90, to);
            SalesStats st = stats(deals, from30);
            sales30d = st.sales30;
            sales90d = st.sales90;
            dealSamples = deals.size();
            dealAvg = st.avg;
            history = st.prices;
            marketPrice = marketPriceService.referencePrice("CLOTHING", null, null, currentPrice);
        } else {
            throw new BusinessException(ErrorCode.INVALID, "不支持的定价对象类型：" + type);
        }

        if (oldest != null) {
            ageDays = (int) Math.max(0, ChronoUnit.DAYS.between(oldest, today));
        } else {
            Object created = p.get("created_at");
            ageDays = created instanceof java.sql.Timestamp ts
                    ? (int) Math.max(0, ChronoUnit.DAYS.between(ts.toLocalDateTime().toLocalDate(), today)) : 0;
        }

        BigDecimal dayOpen = null;
        if (withDayOpen) {
            dayOpen = dayOpenPrice(productId, effectiveSku, itemCode, today);
        }
        return new PricingObject(type, productId, effectiveSku, itemCode, grade, isbn, categoryId, title,
                str(p.get("product_code")), currentPrice, listPrice, marketPrice, unitCost, costQty, oldest,
                ageDays, stockQty, sales30d, sales90d, history, dealAvg, dealSamples, dayOpen);
    }

    /** 批量生成调价单/快照时的候选对象：在售且仍有库存的图书 SKU 与在库服装单品。 */
    List<ObjectRef> eligibleObjects() {
        List<ObjectRef> out = new ArrayList<>();
        for (Map<String, Object> r : db.queryForList("""
            SELECT bs.sku_id, bs.product_id FROM book_sku bs JOIN product p ON p.id=bs.product_id
            WHERE p.status='ON_SALE' AND p.product_type='BOOK' AND (bs.stock_qty+bs.locked_qty)>0
            ORDER BY bs.sku_id
            """)) {
            out.add(new ObjectRef("BOOK", ((Number) r.get("product_id")).longValue(), ((Number) r.get("sku_id")).longValue()));
        }
        for (Map<String, Object> r : db.queryForList("""
            SELECT p.id FROM product p JOIN clothing_item ci ON ci.product_id=p.id
            WHERE p.status='ON_SALE' AND p.product_type='CLOTHING' AND ci.status IN ('IN_STOCK','LOCKED')
            ORDER BY p.id
            """)) {
            out.add(new ObjectRef("CLOTHING", ((Number) r.get("id")).longValue(), null));
        }
        return out;
    }

    private BigDecimal dayOpenPrice(long productId, Long skuId, String itemCode, LocalDate date) {
        List<Map<String, Object>> rows;
        if (skuId != null) {
            rows = db.queryForList("""
                SELECT old_price FROM price_change_log WHERE product_id=? AND sku_id=? AND business_date=?
                ORDER BY id ASC LIMIT 1
                """, productId, skuId, date);
        } else {
            rows = db.queryForList("""
                SELECT old_price FROM price_change_log WHERE product_id=? AND sku_id IS NULL AND business_date=?
                ORDER BY id ASC LIMIT 1
                """, productId, date);
        }
        return rows.isEmpty() ? null : dec(rows.get(0).get("old_price"));
    }

    // ---------- 净成交（剔除退货与测试数据） ----------

    private record SalesStats(int sales30, int sales90, BigDecimal avg, List<BigDecimal> prices) {}

    private List<Map<String, Object>> deals(String type, String isbn, String grade, Long categoryId,
                                            LocalDateTime from, LocalDateTime to) {
        if ("BOOK".equals(type)) {
            return db.queryForList("""
                SELECT oi.unit_price, oi.quantity, om.created_at
                FROM order_item oi
                JOIN order_master om ON om.id = oi.order_id
                JOIN book_sku bs ON bs.sku_id = oi.sku_id
                JOIN product p ON p.id = oi.product_id
                LEFT JOIN refund_record rr ON rr.order_id = om.id
                WHERE oi.product_type='BOOK' AND bs.isbn=? AND bs.grade=?
                  AND om.status IN ('PAID','SHIPPED','COMPLETED')
                  AND om.created_at >= ? AND om.created_at < ?
                  AND (rr.order_id IS NULL OR rr.status <> 'SUCCESS')
                  AND p.product_code NOT LIKE 'TEST%'
                  AND om.order_no NOT LIKE 'TEST%'
                  AND om.request_key NOT LIKE 'TEST%'
                ORDER BY om.created_at, oi.id
                """, isbn, grade, from, to);
        }
        return db.queryForList("""
            SELECT oi.unit_price, oi.quantity, om.created_at
            FROM order_item oi
            JOIN order_master om ON om.id = oi.order_id
            JOIN product p ON p.id = oi.product_id
            JOIN clothing_item ci ON ci.product_id = oi.product_id
            LEFT JOIN refund_record rr ON rr.order_id = om.id
            WHERE oi.product_type='CLOTHING' AND p.category_id=? AND COALESCE(ci.grade,'')=?
              AND om.status IN ('PAID','SHIPPED','COMPLETED')
              AND om.created_at >= ? AND om.created_at < ?
              AND (rr.order_id IS NULL OR rr.status <> 'SUCCESS')
              AND p.product_code NOT LIKE 'TEST%'
              AND om.order_no NOT LIKE 'TEST%'
              AND om.request_key NOT LIKE 'TEST%'
            ORDER BY om.created_at, oi.id
            """, categoryId == null ? -1L : categoryId, grade == null ? "" : grade, from, to);
    }

    private SalesStats stats(List<Map<String, Object>> deals, LocalDateTime from30) {
        int s30 = 0, s90 = 0;
        BigDecimal sum = BigDecimal.ZERO;
        List<BigDecimal> prices = new ArrayList<>();
        for (var d : deals) {
            int qty = PricingPolicyService.num(d.get("quantity"));
            BigDecimal price = dec(d.get("unit_price"));
            s90 += qty;
            Object created = d.get("created_at");
            LocalDateTime t = created instanceof java.sql.Timestamp ts ? ts.toLocalDateTime()
                    : created instanceof LocalDateTime ldt ? ldt : null;
            if (t != null && !t.isBefore(from30)) s30 += qty;
            if (price != null) {
                prices.add(price);
                sum = sum.add(price.multiply(BigDecimal.valueOf(qty)));
            }
        }
        BigDecimal avg = s90 > 0 ? sum.divide(BigDecimal.valueOf(s90), 2, RoundingMode.HALF_UP) : null;
        return new SalesStats(s30, s90, avg, prices);
    }

    // ---------- 成本批次 ----------

    /** 剩余批次加权成本：Σ(剩余数量×单价)/Σ剩余数量，保留两位；库龄取最早剩余批次入库日。 */
    CostInfo cost(List<Map<String, Object>> rows) {
        BigDecimal sum = BigDecimal.ZERO;
        int qty = 0;
        LocalDate oldest = null;
        for (var r : rows) {
            int remain = PricingPolicyService.num(r.get("qty_remaining"));
            if (remain <= 0) continue;
            BigDecimal uc = dec(r.get("unit_cost"));
            sum = sum.add(uc.multiply(BigDecimal.valueOf(remain)));
            qty += remain;
            Object d = r.get("inbound_date");
            LocalDate ld = d instanceof Date sqlDate ? sqlDate.toLocalDate()
                    : d instanceof LocalDate l ? l : null;
            if (ld != null && (oldest == null || ld.isBefore(oldest))) oldest = ld;
        }
        BigDecimal avg = qty > 0 ? sum.divide(BigDecimal.valueOf(qty), 2, RoundingMode.HALF_UP) : null;
        return new CostInfo(avg, qty, oldest);
    }

    private List<Map<String, Object>> batchRows(long productId, Long skuId) {
        if (skuId != null) {
            return db.queryForList("""
                SELECT id,qty_remaining,unit_cost,inbound_date FROM price_cost_batch
                WHERE product_id=? AND sku_id=? AND qty_remaining>0 ORDER BY inbound_date, id
                """, productId, skuId);
        }
        return db.queryForList("""
            SELECT id,qty_remaining,unit_cost,inbound_date FROM price_cost_batch
            WHERE product_id=? AND sku_id IS NULL AND qty_remaining>0 ORDER BY inbound_date, id
            """, productId);
    }

    /** 批次明细（管理端解释展示用）。 */
    List<Map<String, Object>> batches(long productId, Long skuId) {
        List<Map<String, Object>> rows = batchRows(productId, skuId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("batchId", String.valueOf(r.get("id")));
            m.put("qtyRemaining", r.get("qty_remaining"));
            m.put("unitCost", PricingEngine.money(dec(r.get("unit_cost"))));
            m.put("inboundDate", String.valueOf(r.get("inbound_date")));
            out.add(m);
        }
        return out;
    }

    /** 追加成本批次（回收结算/入库确认/演示数据）。 */
    void addBatch(long productId, Long skuId, String itemCode, String sourceType, Long sourceRef,
                  LocalDate inboundDate, int qty, BigDecimal unitCost) {
        if (qty <= 0 || unitCost == null) return;
        db.update("""
            INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
            VALUES(?,?,?,?,?,?,?,?,?)
            """, productId, skuId, itemCode, sourceType, sourceRef, inboundDate, qty, qty,
                unitCost.setScale(2, RoundingMode.HALF_UP));
    }

    // ---------- 工具 ----------

    /** 同款（同 ISBN/同品类）近 90 天净成交价列表（回测与快照用）。 */
    List<BigDecimal> historyPrices(String type, String isbn, String grade, Long categoryId, LocalDate date) {
        LocalDateTime from = date.minusDays(89).atStartOfDay();
        LocalDateTime to = date.plusDays(1).atStartOfDay();
        return stats(deals(type, isbn, grade, categoryId, from, to), from).prices;
    }

    Map<String, Object> productRow(long productId) {
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM product WHERE id=?", productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        return rows.get(0);
    }

    static BigDecimal dec(Object o) { return PricingPolicyService.dec(o); }

    static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
