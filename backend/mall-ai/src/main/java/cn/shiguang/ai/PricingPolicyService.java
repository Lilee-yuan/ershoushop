package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 定价策略配置（pricing_policy 单行 id=1）：可配参数、自动执行开关、最近一次回测结果。
 * 所有参数集中在此，PricingEngine 为纯函数便于单测；修改参数只影响后续生成的新调价单。
 */
@Service
class PricingPolicyService {
    private final JdbcTemplate db;

    PricingPolicyService(JdbcTemplate db) { this.db = db; }

    /** 策略快照（不可变）。 */
    static final class Policy {
        boolean autoEnabled;
        boolean backtestPassed;
        BigDecimal fulfillCost;
        BigDecimal targetMargin;
        BigDecimal minMargin;
        BigDecimal deviationLimit;
        BigDecimal dailyLimit;
        BigDecimal hotLimit;
        int slowAfterDays;
        int slowStepDays;
        BigDecimal slowStepRate;
        BigDecimal ageFloor;
        int hotSales30d;
        BigDecimal hotUplift;
        BigDecimal hotMaxUplift;
        int l2MinSamples;
        BigDecimal l2Weight;
        BigDecimal marketFactor;
        Map<String, BigDecimal> gradeFactors = new LinkedHashMap<>();
        int recycleOverstockStock;
        int recycleHotSales;
        Map<String, Object> lastBacktest;
    }

    Policy load() {
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM pricing_policy WHERE id=1");
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.INTERNAL, "定价策略未初始化");
        Map<String, Object> r = rows.get(0);
        Policy p = new Policy();
        p.autoEnabled = bool(r.get("auto_enabled"));
        p.backtestPassed = bool(r.get("backtest_passed"));
        p.fulfillCost = dec(r.get("fulfill_cost"));
        p.targetMargin = dec(r.get("target_margin"));
        p.minMargin = dec(r.get("min_margin"));
        p.deviationLimit = dec(r.get("deviation_limit"));
        p.dailyLimit = dec(r.get("daily_limit"));
        p.hotLimit = dec(r.get("hot_limit"));
        p.slowAfterDays = num(r.get("slow_after_days"));
        p.slowStepDays = num(r.get("slow_step_days"));
        p.slowStepRate = dec(r.get("slow_step_rate"));
        p.ageFloor = dec(r.get("age_floor"));
        p.hotSales30d = num(r.get("hot_sales_30d"));
        p.hotUplift = dec(r.get("hot_uplift"));
        p.hotMaxUplift = dec(r.get("hot_max_uplift"));
        p.l2MinSamples = num(r.get("l2_min_samples"));
        p.l2Weight = dec(r.get("l2_weight"));
        p.marketFactor = dec(r.get("market_factor"));
        p.recycleOverstockStock = num(r.get("recycle_overstock_stock"));
        p.recycleHotSales = num(r.get("recycle_hot_sales"));
        p.gradeFactors = parseGradeFactors(r.get("grade_factors"));
        if (r.get("last_backtest_json") != null) {
            try {
                p.lastBacktest = Json.mapper.readValue(String.valueOf(r.get("last_backtest_json")),
                        Json.mapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class));
            } catch (Exception ignored) { p.lastBacktest = null; }
        }
        return p;
    }

    Map<String, Object> view() {
        Policy p = load();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("autoEnabled", p.autoEnabled);
        out.put("backtestPassed", p.backtestPassed);
        out.put("fulfillCost", plain(p.fulfillCost));
        out.put("targetMargin", plain(p.targetMargin));
        out.put("minMargin", plain(p.minMargin));
        out.put("deviationLimit", plain(p.deviationLimit));
        out.put("dailyLimit", plain(p.dailyLimit));
        out.put("hotLimit", plain(p.hotLimit));
        out.put("slowAfterDays", p.slowAfterDays);
        out.put("slowStepDays", p.slowStepDays);
        out.put("slowStepRate", plain(p.slowStepRate));
        out.put("ageFloor", plain(p.ageFloor));
        out.put("hotSales30d", p.hotSales30d);
        out.put("hotUplift", plain(p.hotUplift));
        out.put("hotMaxUplift", plain(p.hotMaxUplift));
        out.put("l2MinSamples", p.l2MinSamples);
        out.put("l2Weight", plain(p.l2Weight));
        out.put("marketFactor", plain(p.marketFactor));
        out.put("gradeFactors", p.gradeFactors);
        out.put("recycleOverstockStock", p.recycleOverstockStock);
        out.put("recycleHotSales", p.recycleHotSales);
        out.put("lastBacktest", p.lastBacktest);
        return out;
    }

    /** 更新可调参数（未传字段保持不变），并校验取值范围。 */
    void update(Map<String, Object> body) {
        if (body == null || body.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "没有可更新的参数");
        Policy cur = load();
        Map<String, Object> sets = new LinkedHashMap<>();
        if (body.containsKey("fulfillCost")) {
            BigDecimal v = reqDecimal(body.get("fulfillCost"), "fulfillCost", BigDecimal.ZERO, new BigDecimal("100000"));
            sets.put("fulfill_cost", v);
        }
        if (body.containsKey("targetMargin")) {
            BigDecimal v = reqDecimal(body.get("targetMargin"), "targetMargin", BigDecimal.ZERO, new BigDecimal("0.9999"));
            sets.put("target_margin", v);
        }
        if (body.containsKey("minMargin")) {
            BigDecimal v = reqDecimal(body.get("minMargin"), "minMargin", BigDecimal.ZERO, new BigDecimal("0.9999"));
            if (v.compareTo(cur.targetMargin) >= 0) throw new BusinessException(ErrorCode.INVALID, "最低毛利率必须小于目标毛利率");
            sets.put("min_margin", v);
        }
        if (body.containsKey("deviationLimit")) {
            sets.put("deviation_limit", reqDecimal(body.get("deviationLimit"), "deviationLimit", new BigDecimal("0.0001"), BigDecimal.ONE));
        }
        if (body.containsKey("dailyLimit")) {
            sets.put("daily_limit", reqDecimal(body.get("dailyLimit"), "dailyLimit", new BigDecimal("0.0001"), BigDecimal.ONE));
        }
        if (body.containsKey("hotLimit")) {
            sets.put("hot_limit", reqDecimal(body.get("hotLimit"), "hotLimit", BigDecimal.ZERO, BigDecimal.ONE));
        }
        if (body.containsKey("slowAfterDays")) sets.put("slow_after_days", reqInt(body.get("slowAfterDays"), "slowAfterDays", 1, 3650));
        if (body.containsKey("slowStepDays")) sets.put("slow_step_days", reqInt(body.get("slowStepDays"), "slowStepDays", 1, 3650));
        if (body.containsKey("slowStepRate")) {
            sets.put("slow_step_rate", reqDecimal(body.get("slowStepRate"), "slowStepRate", BigDecimal.ZERO, BigDecimal.ONE));
        }
        if (body.containsKey("ageFloor")) {
            sets.put("age_floor", reqDecimal(body.get("ageFloor"), "ageFloor", new BigDecimal("0.0001"), BigDecimal.ONE));
        }
        if (body.containsKey("hotSales30d")) sets.put("hot_sales_30d", reqInt(body.get("hotSales30d"), "hotSales30d", 1, 100000));
        if (body.containsKey("hotUplift")) {
            sets.put("hot_uplift", reqDecimal(body.get("hotUplift"), "hotUplift", BigDecimal.ZERO, BigDecimal.ONE));
        }
        if (body.containsKey("hotMaxUplift")) {
            sets.put("hot_max_uplift", reqDecimal(body.get("hotMaxUplift"), "hotMaxUplift", BigDecimal.ZERO, BigDecimal.ONE));
        }
        if (body.containsKey("l2MinSamples")) sets.put("l2_min_samples", reqInt(body.get("l2MinSamples"), "l2MinSamples", 1, 100000));
        if (body.containsKey("l2Weight")) {
            sets.put("l2_weight", reqDecimal(body.get("l2Weight"), "l2Weight", BigDecimal.ZERO, BigDecimal.ONE));
        }
        if (body.containsKey("marketFactor")) {
            sets.put("market_factor", reqDecimal(body.get("marketFactor"), "marketFactor", new BigDecimal("0.0001"), new BigDecimal("100")));
        }
        if (body.containsKey("recycleOverstockStock")) {
            sets.put("recycle_overstock_stock", reqInt(body.get("recycleOverstockStock"), "recycleOverstockStock", 1, 100000));
        }
        if (body.containsKey("recycleHotSales")) {
            sets.put("recycle_hot_sales", reqInt(body.get("recycleHotSales"), "recycleHotSales", 1, 100000));
        }
        if (sets.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "没有可更新的参数");
        // 组合校验（基于更新后的值）。
        BigDecimal target = sets.containsKey("target_margin") ? (BigDecimal) sets.get("target_margin") : cur.targetMargin;
        BigDecimal min = sets.containsKey("min_margin") ? (BigDecimal) sets.get("min_margin") : cur.minMargin;
        if (min.compareTo(target) >= 0) throw new BusinessException(ErrorCode.INVALID, "最低毛利率必须小于目标毛利率");
        BigDecimal hotMax = sets.containsKey("hot_max_uplift") ? (BigDecimal) sets.get("hot_max_uplift") : cur.hotMaxUplift;
        BigDecimal hotLimit = sets.containsKey("hot_limit") ? (BigDecimal) sets.get("hot_limit") : cur.hotLimit;
        if (hotMax.compareTo(hotLimit) > 0) throw new BusinessException(ErrorCode.INVALID, "热销上浮上限不得超过热销限幅");
        StringBuilder sql = new StringBuilder("UPDATE pricing_policy SET ");
        List<Object> args = new ArrayList<>();
        for (var e : sets.entrySet()) {
            if (!args.isEmpty()) sql.append(',');
            sql.append(e.getKey()).append("=?");
            args.add(e.getValue());
        }
        sql.append(" WHERE id=1");
        db.update(sql.toString(), args.toArray());
    }

    void setAuto(boolean enabled) {
        Policy p = load();
        if (enabled && !p.backtestPassed) {
            throw new BusinessException(ErrorCode.INVALID, "回测未通过或尚未运行回测，不能开启自动执行（先运行回测）");
        }
        db.update("UPDATE pricing_policy SET auto_enabled=? WHERE id=1", enabled);
    }

    void saveBacktest(Map<String, Object> result, boolean passed, String json) {
        db.update("UPDATE pricing_policy SET last_backtest_json=?, last_backtest_at=NOW(3), backtest_passed=? WHERE id=1",
                json, passed);
        if (!passed) db.update("UPDATE pricing_policy SET auto_enabled=FALSE WHERE id=1");
    }

    // ---------- 解析工具 ----------

    private Map<String, BigDecimal> parseGradeFactors(Object raw) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        out.put("NEW", new BigDecimal("1.10"));
        out.put("LIKE_NEW", new BigDecimal("1.05"));
        out.put("GOOD", new BigDecimal("1.00"));
        out.put("ACCEPTABLE", new BigDecimal("0.85"));
        if (raw == null) return out;
        try {
            var node = Json.mapper.readTree(String.valueOf(raw));
            if (node != null && node.isObject()) {
                node.fields().forEachRemaining(e -> {
                    try { out.put(e.getKey(), new BigDecimal(e.getValue().asText())); } catch (Exception ignored) { }
                });
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static BigDecimal reqDecimal(Object raw, String name, BigDecimal min, BigDecimal max) {
        BigDecimal v;
        try {
            v = new BigDecimal(String.valueOf(raw)).setScale(4, RoundingMode.HALF_UP);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INVALID, name + " 必须是数字");
        }
        if (v.compareTo(min) < 0 || v.compareTo(max) > 0) {
            throw new BusinessException(ErrorCode.INVALID, name + " 超出允许范围 [" + min + ", " + max + "]");
        }
        return v;
    }

    private static int reqInt(Object raw, String name, int min, int max) {
        int v;
        try { v = new BigDecimal(String.valueOf(raw)).intValueExact(); }
        catch (Exception e) { throw new BusinessException(ErrorCode.INVALID, name + " 必须是整数"); }
        if (v < min || v > max) throw new BusinessException(ErrorCode.INVALID, name + " 超出允许范围 [" + min + ", " + max + "]");
        return v;
    }

    static BigDecimal dec(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal b) return b;
        return new BigDecimal(String.valueOf(o));
    }

    static int num(Object o) { return o == null ? 0 : ((Number) o).intValue(); }

    static boolean bool(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return "1".equals(String.valueOf(o)) || "true".equalsIgnoreCase(String.valueOf(o));
    }

    static String plain(BigDecimal v) { return v == null ? null : v.stripTrailingZeros().toPlainString(); }
}
