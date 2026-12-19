package cn.shiguang.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * 三层定价引擎的确定性部分（纯函数，便于单测与审计）：
 * L1 规则保底：基准价 =（回收成本 + 单件固定履约成本）÷（1 − 目标毛利率），
 *              再按品相系数、库龄阶梯折价（超过 90 天后每满 30 天 −5%，下限 0.6）、热销上浮（最多 10%）从基准重算，
 *              折后校验最低毛利率，不满足转人工。
 * L2 统计定价：同 ISBN+品相（服装为同品类+品相）近 90 天净成交价 P25/P50/P75，样本不足标记 cold_start 走纯规则；
 *              样本足够时按权重与 L1 加权，区间与最低毛利底价冲突转人工。
 * 确定性守卫：未限幅建议价相对现价绝对偏差 > 30% 直接挂起；现价非正或缺成本转人工；
 *              其余按每日累计 ≤15%、热销上调另限 10% 限幅；限幅后仍校验最低毛利率。
 * LLM（L3）不在此类中决策，只由 PricingAnomalyService 追加异常标记，进入人工复核。
 * 所有金额/系数均使用 BigDecimal，四舍五入保留两位（系数四位）。
 */
@Service
final class PricingEngine {
    private static final int MONEY = 2;
    private static final int RATE = 4;

    PricingEngine() {}

    /** 定价输入（由 PricingFactorService 从数据库因子构造）。 */
    record Input(String productType, String grade, BigDecimal currentPrice, BigDecimal unitCost,
                 BigDecimal marketPrice, int stockQty, int ageDays, int sales30d, int sales90d,
                 List<BigDecimal> historyPrices, BigDecimal dayOpenPrice) {}

    /** 引擎输出（explain 可直接序列化给管理端展示三因子贡献）。 */
    static final class Result {
        final Map<String, Object> explain = new LinkedHashMap<>();
        BigDecimal basePrice;
        BigDecimal l1;
        BigDecimal l2;
        BigDecimal deterministic;
        BigDecimal suggested;
        BigDecimal costTotal;
        BigDecimal floorPrice;
        boolean manual;
        boolean l2Applied;
        boolean coldStart;
        boolean hot;
        String reasonCode = "NORMAL";
        final Set<String> flags = new LinkedHashSet<>();
        final List<String> manualReasons = new ArrayList<>();
    }

    Result evaluate(Input in, PricingPolicyService.Policy p) {
        Result r = new Result();
        Map<String, Object> ex = r.explain;
        BigDecimal current = in.currentPrice();
        BigDecimal cost = in.unitCost();

        Map<String, Object> inputMap = new LinkedHashMap<>();
        inputMap.put("productType", in.productType());
        inputMap.put("grade", in.grade());
        inputMap.put("currentPrice", money(current));
        inputMap.put("unitCost", money(cost));
        inputMap.put("marketPrice", money(in.marketPrice()));
        inputMap.put("stockQty", in.stockQty());
        inputMap.put("ageDays", in.ageDays());
        inputMap.put("sales30d", in.sales30d());
        inputMap.put("sales90d", in.sales90d());
        inputMap.put("historySamples", in.historyPrices() == null ? 0 : in.historyPrices().size());
        ex.put("input", inputMap);
        ex.put("policy", policySummary(p));

        boolean currentOk = current != null && current.signum() > 0;
        boolean costOk = cost != null && cost.signum() > 0;
        if (!currentOk) {
            flag(r, "NON_POSITIVE_PRICE");
            r.manualReasons.add("现价非正或缺失，转人工");
        }
        if (!costOk) {
            flag(r, "MISSING_COST");
            r.manualReasons.add("缺少回收成本（成本批次缺失），转人工");
        }

        Map<String, Object> l1 = new LinkedHashMap<>();
        if (!costOk) {
            l1.put("available", false);
            l1.put("reason", "缺少成本，无法计算规则基准价");
            ex.put("l1", l1);
            ex.put("l2", Map.of("applied", false, "reason", "缺少成本，统计层不参与"));
            ex.put("deterministic", Map.of("available", false, "reason", "缺少成本"));
            finish(r);
            return r;
        }

        // ---------- L1 规则保底 ----------
        BigDecimal costTotal = cost.add(p.fulfillCost).setScale(MONEY, RoundingMode.HALF_UP);
        BigDecimal base = costTotal.divide(BigDecimal.ONE.subtract(p.targetMargin), MONEY, RoundingMode.HALF_UP);
        String grade = in.grade() == null || in.grade().isBlank() ? "GOOD" : in.grade();
        BigDecimal gradeFactor = p.gradeFactors.getOrDefault(grade, BigDecimal.ONE);
        int ageSteps = in.ageDays() > p.slowAfterDays ? (in.ageDays() - p.slowAfterDays) / p.slowStepDays : 0;
        BigDecimal ageFactor = BigDecimal.ONE.subtract(p.slowStepRate.multiply(BigDecimal.valueOf(ageSteps)));
        if (ageFactor.compareTo(p.ageFloor) < 0) ageFactor = p.ageFloor;

        int hotTier = 0;
        BigDecimal hotUplift = BigDecimal.ZERO;
        if (in.sales30d() >= 2 * p.hotSales30d) {
            hotTier = 2;
            hotUplift = p.hotMaxUplift.min(p.hotLimit);
        } else if (in.sales30d() >= p.hotSales30d) {
            hotTier = 1;
            hotUplift = p.hotUplift.min(p.hotLimit);
        }
        BigDecimal hotFactor = BigDecimal.ONE.add(hotUplift);
        BigDecimal l1Raw = base.multiply(gradeFactor).multiply(ageFactor).multiply(hotFactor)
                .setScale(MONEY, RoundingMode.HALF_UP);
        BigDecimal floor = costTotal.divide(BigDecimal.ONE.subtract(p.minMargin), MONEY, RoundingMode.HALF_UP);
        BigDecimal marginL1 = l1Raw.subtract(costTotal).divide(l1Raw, RATE, RoundingMode.HALF_UP);

        l1.put("available", true);
        l1.put("formula", "(回收成本 + 单件履约成本) ÷ (1 − 目标毛利率) × 品相系数 × 库龄系数 × 热销系数");
        l1.put("unitCost", money(cost));
        l1.put("fulfillCost", money(p.fulfillCost));
        l1.put("costTotal", money(costTotal));
        l1.put("targetMargin", rate(p.targetMargin));
        l1.put("basePrice", money(base));
        l1.put("grade", grade);
        l1.put("gradeFactor", rate(gradeFactor));
        l1.put("ageDays", in.ageDays());
        l1.put("slowAfterDays", p.slowAfterDays);
        l1.put("ageSteps", ageSteps);
        l1.put("ageFactor", rate(ageFactor));
        l1.put("hotTier", hotTier);
        l1.put("hotUplift", rate(hotUplift));
        l1.put("hotFactor", rate(hotFactor));
        l1.put("price", money(l1Raw));
        l1.put("minMargin", rate(p.minMargin));
        l1.put("floorPrice", money(floor));
        l1.put("marginAtL1", rate(marginL1));
        l1.put("minMarginPassed", marginL1.compareTo(p.minMargin) >= 0);
        ex.put("l1", l1);

        r.costTotal = costTotal;
        r.floorPrice = floor;
        r.basePrice = base;
        r.l1 = l1Raw;
        r.hot = hotTier > 0;
        if (ageSteps > 0) flag(r, "SLOW_MOVING");
        if (hotTier > 0) flag(r, "HOT_SALE");
        if (marginL1.compareTo(p.minMargin) < 0) {
            flag(r, "LOW_MARGIN");
            r.manualReasons.add("规则折后毛利率 " + pct(marginL1) + " 低于最低毛利率 " + pct(p.minMargin) + "，转人工");
        }

        // ---------- L2 统计定价 ----------
        List<BigDecimal> history = in.historyPrices() == null ? List.of() : in.historyPrices();
        Map<String, Object> l2 = new LinkedHashMap<>();
        BigDecimal selected;
        if (history.size() < p.l2MinSamples) {
            r.coldStart = true;
            flag(r, "L2_COLD_START");
            l2.put("applied", false);
            l2.put("coldStart", true);
            l2.put("sampleCount", history.size());
            l2.put("minSamples", p.l2MinSamples);
            l2.put("reason", "同款同品相近 90 天净成交样本 " + history.size() + " < 阈值 " + p.l2MinSamples + "，标记 cold_start 走纯规则定价");
            l2.put("selectedPrice", money(l1Raw));
            l2.put("source", "RULE");
            selected = l1Raw;
        } else {
            List<BigDecimal> sorted = new ArrayList<>(history);
            Collections.sort(sorted);
            BigDecimal p25 = quantile(sorted, 0.25);
            BigDecimal p50 = quantile(sorted, 0.50);
            BigDecimal p75 = quantile(sorted, 0.75);
            BigDecimal w = p.l2Weight;
            BigDecimal blended = l1Raw.multiply(BigDecimal.ONE.subtract(w)).add(p50.multiply(w))
                    .setScale(MONEY, RoundingMode.HALF_UP);
            boolean conflict = p25.compareTo(floor) < 0 || blended.compareTo(floor) < 0;
            r.l2Applied = true;
            r.l2 = blended;
            selected = blended;
            l2.put("applied", true);
            l2.put("coldStart", false);
            l2.put("sampleCount", sorted.size());
            l2.put("minSamples", p.l2MinSamples);
            l2.put("p25", money(p25));
            l2.put("p50", money(p50));
            l2.put("p75", money(p75));
            l2.put("weight", rate(w));
            l2.put("l1Weight", rate(BigDecimal.ONE.subtract(w)));
            l2.put("l1Price", money(l1Raw));
            l2.put("blended", money(blended));
            l2.put("floorPrice", money(floor));
            l2.put("floorConflict", conflict);
            l2.put("rangeNote", "[" + money(p25) + ", " + money(p75) + "]");
            l2.put("selectedPrice", money(blended));
            l2.put("source", "BLEND");
            if (conflict) {
                flag(r, "L2_FLOOR_CONFLICT");
                r.manualReasons.add("统计区间 P25=" + money(p25) + " 或统计加权价 " + money(blended)
                        + " 与最低毛利底价 " + money(floor) + " 冲突，转人工");
            }
        }
        ex.put("l2", l2);
        r.deterministic = selected;

        // ---------- 确定性守卫 + 平滑限幅 ----------
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("available", true);
        det.put("price", money(selected));
        det.put("source", r.l2Applied ? "L2_BLEND" : "L1_RULE");
        if (currentOk) {
            BigDecimal dev = selected.subtract(current).abs().divide(current, RATE, RoundingMode.HALF_UP);
            boolean exceeded = dev.compareTo(p.deviationLimit) > 0;
            det.put("deviationFromCurrent", rate(dev));
            det.put("deviationLimit", rate(p.deviationLimit));
            det.put("deviationExceeded", exceeded);
            if (exceeded) {
                flag(r, "DEVIATION_LIMIT");
                r.manualReasons.add("未限幅建议价 " + money(selected) + " 相对现价 " + money(current)
                        + " 偏差 " + pct(dev) + " 超过 " + pct(p.deviationLimit) + " 上限，直接挂起转人工");
            }
        }
        ex.put("deterministic", det);

        Map<String, Object> sm = new LinkedHashMap<>();
        BigDecimal finalPrice = null;
        if (currentOk) {
            BigDecimal dayOpen = in.dayOpenPrice() != null && in.dayOpenPrice().signum() > 0 ? in.dayOpenPrice() : current;
            BigDecimal upLimit = r.hot ? p.dailyLimit.min(p.hotLimit) : p.dailyLimit;
            // 下界向上取整、上界向下取整，保证限幅后的涨跌幅严格不超过上限。
            BigDecimal allowedLow = dayOpen.multiply(BigDecimal.ONE.subtract(p.dailyLimit)).setScale(MONEY, RoundingMode.CEILING);
            BigDecimal allowedHigh = dayOpen.multiply(BigDecimal.ONE.add(upLimit)).setScale(MONEY, RoundingMode.FLOOR);
            finalPrice = selected.max(allowedLow).min(allowedHigh);
            boolean limited = finalPrice.compareTo(selected) != 0;
            String limitedBy = null;
            if (limited) {
                if (finalPrice.compareTo(selected) > 0) {
                    limitedBy = "DAILY_DOWN_LIMIT";
                } else {
                    limitedBy = r.hot ? "HOT_UP_LIMIT" : "DAILY_UP_LIMIT";
                }
            }
            BigDecimal changeRate = finalPrice.subtract(current).divide(current, RATE, RoundingMode.HALF_UP);
            BigDecimal marginFinal = finalPrice.subtract(costTotal).divide(finalPrice, RATE, RoundingMode.HALF_UP);
            sm.put("dayOpenPrice", money(dayOpen));
            sm.put("dailyLimit", rate(p.dailyLimit));
            sm.put("upLimit", rate(upLimit));
            sm.put("hot", r.hot);
            sm.put("allowedLow", money(allowedLow));
            sm.put("allowedHigh", money(allowedHigh));
            sm.put("proposed", money(selected));
            sm.put("limited", limited);
            sm.put("limitedBy", limitedBy);
            sm.put("finalPrice", money(finalPrice));
            sm.put("changeRate", rate(changeRate));
            sm.put("minMargin", rate(p.minMargin));
            sm.put("marginAtFinal", rate(marginFinal));
            sm.put("minMarginPassed", marginFinal.compareTo(p.minMargin) >= 0);
            if (marginFinal.compareTo(p.minMargin) < 0) {
                flag(r, "LOW_MARGIN_FINAL");
                r.manualReasons.add("限幅后毛利率 " + pct(marginFinal) + " 低于最低毛利率 " + pct(p.minMargin) + "，转人工");
            }
            if (finalPrice.compareTo(current) == 0) flag(r, "NO_CHANGE");
            r.suggested = finalPrice;
        }
        ex.put("smoothing", sm);

        finish(r);
        return r;
    }

    private void finish(Result r) {
        // 主原因优先级：阻断/人工类优先于提示类。
        String[] priority = {"MISSING_COST", "NON_POSITIVE_PRICE", "DEVIATION_LIMIT", "L2_FLOOR_CONFLICT",
                "LOW_MARGIN", "LOW_MARGIN_FINAL"};
        for (String code : priority) {
            if (r.flags.contains(code)) {
                r.manual = true;
                r.reasonCode = code;
                r.explain.put("flags", new ArrayList<>(r.flags));
                r.explain.put("manualReasons", new ArrayList<>(r.manualReasons));
                r.explain.put("manual", true);
                r.explain.put("reasonCode", r.reasonCode);
                return;
            }
        }
        r.manual = false;
        if (r.flags.contains("NO_CHANGE")) r.reasonCode = "NO_CHANGE";
        else if (r.flags.contains("SLOW_MOVING") && r.flags.contains("HOT_SALE")) r.reasonCode = "HOT_SALE";
        else if (r.flags.contains("SLOW_MOVING")) r.reasonCode = "SLOW_MOVING";
        else if (r.flags.contains("HOT_SALE")) r.reasonCode = "HOT_SALE";
        else r.reasonCode = "NORMAL";
        r.explain.put("flags", new ArrayList<>(r.flags));
        r.explain.put("manualReasons", new ArrayList<>(r.manualReasons));
        r.explain.put("manual", false);
        r.explain.put("reasonCode", r.reasonCode);
    }

    private static void flag(Result r, String code) { r.flags.add(code); }

    /** 线性插值经验分位数（sorted 已升序），结果保留两位。 */
    static BigDecimal quantile(List<BigDecimal> sorted, double q) {
        int n = sorted.size();
        if (n == 0) return null;
        if (n == 1) return sorted.get(0).setScale(MONEY, RoundingMode.HALF_UP);
        double idx = (n - 1) * q;
        int lo = (int) Math.floor(idx);
        int hi = (int) Math.ceil(idx);
        BigDecimal lowVal = sorted.get(lo);
        BigDecimal highVal = sorted.get(hi);
        BigDecimal frac = BigDecimal.valueOf(idx - lo);
        return lowVal.add(highVal.subtract(lowVal).multiply(frac)).setScale(MONEY, RoundingMode.HALF_UP);
    }

    private static Map<String, Object> policySummary(PricingPolicyService.Policy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fulfillCost", money(p.fulfillCost));
        m.put("targetMargin", rate(p.targetMargin));
        m.put("minMargin", rate(p.minMargin));
        m.put("deviationLimit", rate(p.deviationLimit));
        m.put("dailyLimit", rate(p.dailyLimit));
        m.put("hotLimit", rate(p.hotLimit));
        m.put("slowAfterDays", p.slowAfterDays);
        m.put("slowStepDays", p.slowStepDays);
        m.put("slowStepRate", rate(p.slowStepRate));
        m.put("ageFloor", rate(p.ageFloor));
        m.put("hotSales30d", p.hotSales30d);
        m.put("hotUplift", rate(p.hotUplift));
        m.put("hotMaxUplift", rate(p.hotMaxUplift));
        m.put("l2MinSamples", p.l2MinSamples);
        m.put("l2Weight", rate(p.l2Weight));
        m.put("gradeFactors", p.gradeFactors);
        return m;
    }

    static String money(BigDecimal v) { return v == null ? null : v.setScale(MONEY, RoundingMode.HALF_UP).toPlainString(); }

    static String rate(BigDecimal v) { return v == null ? null : v.setScale(RATE, RoundingMode.HALF_UP).toPlainString(); }

    static String pct(BigDecimal rate) {
        return rate.multiply(new BigDecimal("100")).setScale(1, RoundingMode.HALF_UP).toPlainString() + "%";
    }
}
