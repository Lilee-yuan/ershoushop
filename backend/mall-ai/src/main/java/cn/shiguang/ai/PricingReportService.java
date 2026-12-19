package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * L3 策略周报（SCENE=PRICE_REPORT）：聚合周期内调价记录、销量变化、库存周转、AI 异常与回测结果，
 * 通过 LLM 生成 Markdown 策略分析报告并归档到 pricing_report，可按周期查询。
 */
@Service
class PricingReportService {
    private final JdbcTemplate db;
    private final LlmClient llm;
    private final PromptTemplateService templates;
    private final PricingPolicyService policyService;

    PricingReportService(JdbcTemplate db, LlmClient llm, PromptTemplateService templates,
                         PricingPolicyService policyService) {
        this.db = db;
        this.llm = llm;
        this.templates = templates;
        this.policyService = policyService;
    }

    Map<String, Object> generate(LocalDate start, LocalDate end, Long actorId) {
        LocalDate today = LocalDate.now();
        LocalDate periodEnd = end == null ? today : end;
        LocalDate periodStart = start == null ? periodEnd.minusDays(6) : start;
        if (periodStart.isAfter(periodEnd)) throw new BusinessException(ErrorCode.INVALID, "周期开始日期不能晚于结束日期");
        String period = periodStart + "~" + periodEnd;
        Map<String, Object> stats = collectStats(periodStart, periodEnd);
        stats.put("period", period);

        String templateVersion = null;
        String markdown;
        String model = "mock";
        try {
            String factsJson = Json.mapper.writeValueAsString(stats);
            String prompt = templates.render("PRICE_REPORT", "price_report",
                    Map.of("period", period, "facts", factsJson), "REPORT:" + period);
            templateVersion = AiTaskContext.templateVersion();
            LlmClient.ChatResponse resp = llm.chat("PRICE_REPORT",
                    new LlmClient.ChatRequest(List.of(new LlmClient.ChatMessage("user", prompt)), 0.3, 1600));
            markdown = resp.content();
            if (markdown == null || markdown.isBlank()) throw new IllegalStateException("模型返回空报告");
            if (resp.model() != null) model = resp.model();
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.AI_FAILED, "策略周报生成失败：" + e.getMessage());
        } finally {
            AiTaskContext.clear();
        }

        db.update("""
            INSERT INTO pricing_report(report_type,period_start,period_end,scene,markdown,stats_json,model,created_by)
            VALUES('WEEKLY',?,?,'PRICE_REPORT',?,?,?,?)
            """, periodStart, periodEnd, markdown, Json.write(stats), model, actorId);
        Long id = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String, Object> out = detail(id);
        out.put("templateVersion", templateVersion);
        return out;
    }

    List<Map<String, Object>> list(int page, int size) {
        int p = Math.max(1, page), s = Math.min(50, Math.max(1, size));
        List<Map<String, Object>> rows = db.queryForList("""
            SELECT id,report_type,period_start,period_end,scene,model,created_by,created_at,
                   CHAR_LENGTH(markdown) AS markdown_length
            FROM pricing_report ORDER BY id DESC LIMIT ? OFFSET ?
            """, s, (p - 1) * s);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(r.get("id")));
            m.put("reportType", r.get("report_type"));
            m.put("periodStart", String.valueOf(r.get("period_start")));
            m.put("periodEnd", String.valueOf(r.get("period_end")));
            m.put("scene", r.get("scene"));
            m.put("model", r.get("model"));
            m.put("markdownLength", r.get("markdown_length"));
            m.put("createdAt", String.valueOf(r.get("created_at")));
            out.add(m);
        }
        return out;
    }

    Map<String, Object> detail(long id) {
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM pricing_report WHERE id=?", id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "周报不存在");
        Map<String, Object> r = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(r.get("id")));
        out.put("reportType", r.get("report_type"));
        out.put("periodStart", String.valueOf(r.get("period_start")));
        out.put("periodEnd", String.valueOf(r.get("period_end")));
        out.put("scene", r.get("scene"));
        out.put("markdown", r.get("markdown"));
        out.put("model", r.get("model"));
        out.put("createdAt", String.valueOf(r.get("created_at")));
        if (r.get("stats_json") != null) {
            try {
                out.put("stats", Json.mapper.readValue(String.valueOf(r.get("stats_json")),
                        Json.mapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class)));
            } catch (Exception ignored) { }
        }
        return out;
    }

    // ---------- 统计聚合 ----------

    private Map<String, Object> collectStats(LocalDate start, LocalDate end) {
        Map<String, Object> stats = new LinkedHashMap<>();

        // 调价单：状态与原因分布。
        Map<String, Object> tasks = new LinkedHashMap<>();
        int total = 0, applied = 0, pending = 0, manualReview = 0, ignored = 0, slow = 0, hot = 0;
        Map<String, Integer> reasons = new LinkedHashMap<>();
        for (var r : db.queryForList("""
            SELECT status, reason_code, COUNT(*) c FROM price_adjust_task
            WHERE business_date BETWEEN ? AND ? GROUP BY status, reason_code
            """, start, end)) {
            int c = PricingPolicyService.num(r.get("c"));
            total += c;
            String st = String.valueOf(r.get("status"));
            switch (st) {
                case "APPLIED" -> applied += c;
                case "PENDING" -> pending += c;
                case "MANUAL_REVIEW" -> manualReview += c;
                case "IGNORED" -> ignored += c;
                default -> { }
            }
            String rc = r.get("reason_code") == null ? "NORMAL" : String.valueOf(r.get("reason_code"));
            if ("SLOW_MOVING".equals(rc)) slow += c;
            if ("HOT_SALE".equals(rc)) hot += c;
            reasons.merge(rc, c, Integer::sum);
        }
        tasks.put("total", total);
        tasks.put("applied", applied);
        tasks.put("pending", pending);
        tasks.put("manualReview", manualReview);
        tasks.put("ignored", ignored);
        tasks.put("slowMoving", slow);
        tasks.put("hotSale", hot);
        stats.put("tasks", tasks);
        stats.put("reasonCounts", reasons);

        // 价格变更记录（含人工改价）。
        int changeCount = 0, up = 0, down = 0, manualChanges = 0;
        BigDecimal sumUp = BigDecimal.ZERO, sumDown = BigDecimal.ZERO;
        for (var r : db.queryForList("""
            SELECT old_price,new_price,trigger_type FROM price_change_log WHERE business_date BETWEEN ? AND ?
            """, start, end)) {
            BigDecimal oldP = PricingPolicyService.dec(r.get("old_price"));
            BigDecimal newP = PricingPolicyService.dec(r.get("new_price"));
            if (oldP == null || newP == null || oldP.signum() <= 0) continue;
            changeCount++;
            if ("MANUAL".equals(String.valueOf(r.get("trigger_type")))) manualChanges++;
            if (newP.compareTo(oldP) > 0) {
                up++;
                sumUp = sumUp.add(newP.subtract(oldP).divide(oldP, 4, RoundingMode.HALF_UP));
            } else if (newP.compareTo(oldP) < 0) {
                down++;
                sumDown = sumDown.add(oldP.subtract(newP).divide(oldP, 4, RoundingMode.HALF_UP));
            }
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("count", changeCount);
        changes.put("up", up);
        changes.put("down", down);
        changes.put("manual", manualChanges);
        changes.put("avgUpRate", up > 0 ? sumUp.divide(BigDecimal.valueOf(up), 4, RoundingMode.HALF_UP).toPlainString() : "0");
        changes.put("avgDownRate", down > 0 ? sumDown.divide(BigDecimal.valueOf(down), 4, RoundingMode.HALF_UP).toPlainString() : "0");
        stats.put("changes", changes);

        // 销量：本周 vs 上周（净成交，剔除退货与测试数据）。
        LocalDate prevStart = start.minusDays(7);
        LocalDate prevEnd = start.minusDays(1);
        Map<String, Object> thisWeek = salesBetween(start, end);
        Map<String, Object> lastWeek = salesBetween(prevStart, prevEnd);
        int q1 = PricingPolicyService.num(thisWeek.get("qty")), q0 = PricingPolicyService.num(lastWeek.get("qty"));
        BigDecimal a1 = PricingPolicyService.dec(thisWeek.get("amount"));
        BigDecimal a0 = PricingPolicyService.dec(lastWeek.get("amount"));
        Map<String, Object> sales = new LinkedHashMap<>();
        sales.put("thisWeekQty", q1);
        sales.put("thisWeekAmount", a1 == null ? "0" : a1.toPlainString());
        sales.put("lastWeekQty", q0);
        sales.put("lastWeekAmount", a0 == null ? "0" : a0.toPlainString());
        sales.put("wowQtyRate", q0 > 0 ? BigDecimal.valueOf(q1 - q0).divide(BigDecimal.valueOf(q0), 4, RoundingMode.HALF_UP).toPlainString() : "N/A");
        stats.put("sales", sales);

        // 库存周转：最近一期快照。
        Map<String, Object> inventory = new LinkedHashMap<>();
        var snapDates = db.queryForList(
            "SELECT MAX(business_date) d FROM price_factor_snapshot WHERE business_date <= ?", end);
        Object maxD = snapDates.isEmpty() ? null : snapDates.get(0).get("d");
        if (maxD != null) {
            var inv = db.queryForList("""
                SELECT SUM(stock_qty) stock, SUM(CASE WHEN age_days>90 THEN stock_qty ELSE 0 END) slow_stock,
                       SUM(sales_90d) sales90, SUM(CASE WHEN cold_start THEN 1 ELSE 0 END) cold
                FROM price_factor_snapshot WHERE business_date=?
                """, maxD).get(0);
            int stock = PricingPolicyService.num(inv.get("stock"));
            int sales90 = PricingPolicyService.num(inv.get("sales90"));
            inventory.put("snapshotDate", String.valueOf(maxD));
            inventory.put("totalStock", stock);
            inventory.put("slowStock", PricingPolicyService.num(inv.get("slow_stock")));
            inventory.put("sales90d", sales90);
            inventory.put("coldStartObjects", PricingPolicyService.num(inv.get("cold")));
            inventory.put("turnover", stock > 0 ? BigDecimal.valueOf(sales90).divide(BigDecimal.valueOf(stock), 2, RoundingMode.HALF_UP).toPlainString() : "0");
        } else {
            inventory.put("snapshotDate", null);
            inventory.put("note", "周期内没有因子快照，数据待补充");
        }
        stats.put("inventory", inventory);

        // 异常：AI 标记异常与转人工原因。
        List<Map<String, Object>> anomalies = new ArrayList<>();
        for (var r : db.queryForList("""
            SELECT id, product_id, reason_code, ai_reason FROM price_adjust_task
            WHERE business_date BETWEEN ? AND ? AND (ai_anomaly=1 OR status='MANUAL_REVIEW')
            ORDER BY id LIMIT 10
            """, start, end)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("taskId", String.valueOf(r.get("id")));
            m.put("productId", String.valueOf(r.get("product_id")));
            m.put("reasonCode", r.get("reason_code"));
            m.put("aiReason", r.get("ai_reason"));
            anomalies.add(m);
        }
        Map<String, Object> anom = new LinkedHashMap<>();
        anom.put("count", anomalies.size());
        anom.put("items", anomalies);
        stats.put("anomalies", anom);

        // 回测摘要。
        PricingPolicyService.Policy p = policyService.load();
        Map<String, Object> backtest = new LinkedHashMap<>();
        if (p.lastBacktest == null) {
            backtest.put("available", false);
            backtest.put("passed", p.backtestPassed);
        } else {
            backtest.put("available", true);
            backtest.put("passed", p.backtestPassed);
            backtest.put("coverage", p.lastBacktest.get("coverage"));
            backtest.put("modelMape", p.lastBacktest.get("modelMape"));
            backtest.put("ruleMape", p.lastBacktest.get("ruleMape"));
            backtest.put("validationSamples", p.lastBacktest.get("validationSamples"));
        }
        backtest.put("autoEnabled", p.autoEnabled);
        stats.put("backtest", backtest);
        stats.put("marketFactor", p.marketFactor.toPlainString());
        return stats;
    }

    private Map<String, Object> salesBetween(LocalDate start, LocalDate end) {
        return db.queryForList("""
            SELECT COALESCE(SUM(oi.quantity),0) qty, COALESCE(SUM(oi.quantity*oi.unit_price),0) amount
            FROM order_item oi JOIN order_master om ON om.id=oi.order_id JOIN product p ON p.id=oi.product_id
            LEFT JOIN refund_record rr ON rr.order_id=om.id
            WHERE om.status IN ('PAID','SHIPPED','COMPLETED')
              AND om.created_at >= ? AND om.created_at < ?
              AND (rr.order_id IS NULL OR rr.status <> 'SUCCESS')
              AND p.product_code NOT LIKE 'TEST%' AND om.order_no NOT LIKE 'TEST%' AND om.request_key NOT LIKE 'TEST%'
            """, start.atStartOfDay(), end.plusDays(1).atStartOfDay()).get(0);
    }
}
