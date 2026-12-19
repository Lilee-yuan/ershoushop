package cn.shiguang.recycle;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 回收报价读取销售定价因子（阶段十联动）：
 * 只读取「上个已完成周期」的因子快照（business_date 严格早于今天的最新一期），当日生成的快照不参与回收报价；
 * 回收单一旦进入已确认/已结算（报价冻结），不再重新读取因子改价。
 */
@Service
class SalePricingLinkService {
    private final JdbcTemplate db;
    private final RecycleLinkPolicy policy = new RecycleLinkPolicy();
    private final int defaultOverstockStock;
    private final int defaultHotSales;

    SalePricingLinkService(JdbcTemplate db,
                           @org.springframework.beans.factory.annotation.Value("${recycle.link.overstock-stock:4}") int overstockStock,
                           @org.springframework.beans.factory.annotation.Value("${recycle.link.hot-sales:3}") int hotSales) {
        this.db = db;
        this.defaultOverstockStock = overstockStock;
        this.defaultHotSales = hotSales;
    }

    record Link(boolean applied, String snapshotDate, BigDecimal factor, String reason, int stock, int sales30) {}

    Link bookLink(String isbn) {
        return link("BOOK", isbn, null);
    }

    Link clothingLink(long categoryId) {
        return link("CLOTHING", null, categoryId);
    }

    private Link link(String type, String isbn, Long categoryId) {
        LocalDate period = completedPeriod();
        if (period == null) {
            return new Link(false, null, BigDecimal.ONE, "尚无已完成周期的定价因子快照，回收系数维持 1.0", 0, 0);
        }
        int overstock = defaultOverstockStock;
        int hot = defaultHotSales;
        try {
            List<Map<String, Object>> policyRows = db.queryForList(
                "SELECT recycle_overstock_stock, recycle_hot_sales FROM pricing_policy WHERE id=1");
            if (!policyRows.isEmpty()) {
                Object o = policyRows.get(0).get("recycle_overstock_stock");
                Object h = policyRows.get(0).get("recycle_hot_sales");
                if (o instanceof Number n) overstock = n.intValue();
                if (h instanceof Number n) hot = n.intValue();
            }
        } catch (Exception ignored) {
            // 策略表不可用时用默认阈值。
        }
        List<Map<String, Object>> rows = "BOOK".equals(type)
            ? db.queryForList("""
                SELECT COALESCE(SUM(stock_qty),0) stock, COALESCE(SUM(sales_30d),0) sales30
                FROM price_factor_snapshot WHERE business_date=? AND product_type='BOOK' AND isbn=?
                """, period, isbn)
            : db.queryForList("""
                SELECT COALESCE(SUM(stock_qty),0) stock, COALESCE(SUM(sales_30d),0) sales30
                FROM price_factor_snapshot WHERE business_date=? AND product_type='CLOTHING' AND category_id=?
                """, period, categoryId == null ? -1L : categoryId);
        Map<String, Object> r = rows.isEmpty() ? Map.of() : rows.get(0);
        int stock = r.get("stock") instanceof Number n ? n.intValue() : 0;
        int sales30 = r.get("sales30") instanceof Number n ? n.intValue() : 0;
        RecycleLinkPolicy.Result res = policy.compute(stock, sales30, overstock, hot);
        return new Link(true, period.toString(), res.factor(), res.reason(), stock, sales30);
    }

    /** 上个已完成周期：严格早于今天的最新快照业务日；没有则返回 null。 */
    LocalDate completedPeriod() {
        List<Map<String, Object>> rows = db.queryForList(
            "SELECT MAX(business_date) d FROM price_factor_snapshot WHERE business_date < CURDATE()");
        if (rows.isEmpty() || rows.get(0).get("d") == null) return null;
        Object d = rows.get(0).get("d");
        if (d instanceof Date sqlDate) return sqlDate.toLocalDate();
        if (d instanceof LocalDate ld) return ld;
        return LocalDate.parse(String.valueOf(d).substring(0, 10));
    }
}
