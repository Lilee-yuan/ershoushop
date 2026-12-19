package cn.shiguang.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class PricingEngineTest {
    private final PricingEngine engine = new PricingEngine();

    private static PricingPolicyService.Policy policy() {
        PricingPolicyService.Policy p = new PricingPolicyService.Policy();
        p.fulfillCost = new BigDecimal("0");
        p.targetMargin = new BigDecimal("0.20");
        p.minMargin = new BigDecimal("0.08");
        p.deviationLimit = new BigDecimal("0.30");
        p.dailyLimit = new BigDecimal("0.15");
        p.hotLimit = new BigDecimal("0.10");
        p.slowAfterDays = 90;
        p.slowStepDays = 30;
        p.slowStepRate = new BigDecimal("0.05");
        p.ageFloor = new BigDecimal("0.60");
        p.hotSales30d = 5;
        p.hotUplift = new BigDecimal("0.05");
        p.hotMaxUplift = new BigDecimal("0.10");
        p.l2MinSamples = 12;
        p.l2Weight = new BigDecimal("0.50");
        p.gradeFactors = new LinkedHashMap<>(Map.of(
                "NEW", new BigDecimal("1.10"), "LIKE_NEW", new BigDecimal("1.05"),
                "GOOD", new BigDecimal("1.00"), "ACCEPTABLE", new BigDecimal("0.85")));
        return p;
    }

    private PricingEngine.Input input(String current, String cost, int ageDays, int sales30d, List<BigDecimal> history) {
        return new PricingEngine.Input("BOOK", "GOOD", new BigDecimal(current),
                cost == null ? null : new BigDecimal(cost), null, 3, ageDays, sales30d, sales30d, history, null);
    }

    private static List<BigDecimal> prices(String... values) {
        return Arrays.stream(values).map(BigDecimal::new).toList();
    }

    @Test
    void basePriceFromCostAndMargin() {
        PricingEngine.Result r = engine.evaluate(input("100", "80", 0, 0, List.of()), policy());
        assertEquals("100.00", PricingEngine.money(r.basePrice), "成本 80、目标毛利 20% 时基准价应为 100");
        assertEquals("100.00", PricingEngine.money(r.l1));
        assertTrue(r.coldStart);
        assertFalse(r.manual);
        assertTrue(r.flags.contains("NO_CHANGE"));
        assertEquals("100.00", PricingEngine.money(r.deterministic));
    }

    @Test
    void slowMovingLadderFivePercentEvery30DaysAfter90WithFloor() {
        // 90 天不折、119 天仍不足一档、120 天 −5%、210 天 −20%、400 天触及 0.6 下限。
        assertEquals("100.00", engine.evaluate(input("100", "80", 90, 0, List.of()), policy()).suggested.toPlainString());
        assertEquals("100.00", engine.evaluate(input("100", "80", 119, 0, List.of()), policy()).suggested.toPlainString());
        PricingEngine.Result d120 = engine.evaluate(input("100", "80", 120, 0, List.of()), policy());
        assertEquals("95.00", PricingEngine.money(d120.l1));
        assertTrue(d120.flags.contains("SLOW_MOVING"));
        assertEquals("SLOW_MOVING", d120.reasonCode);
        assertEquals("80.00", PricingEngine.money(engine.evaluate(input("100", "80", 210, 0, List.of()), policy()).l1));
        PricingEngine.Result floor = engine.evaluate(input("100", "80", 400, 0, List.of()), policy());
        assertEquals("60.00", PricingEngine.money(floor.l1), "库龄系数下限 0.6");
        assertEquals(new BigDecimal("0.6000"), new BigDecimal(((Map<?, ?>) floor.explain.get("l1")).get("ageFactor").toString()));
    }

    @Test
    void hotSaleUpliftCappedAtTenPercent() {
        PricingEngine.Result r = engine.evaluate(input("100", "80", 0, 12, List.of()), policy());
        assertTrue(r.flags.contains("HOT_SALE"));
        assertEquals("110.00", PricingEngine.money(r.l1));
        Map<?, ?> l1 = (Map<?, ?>) r.explain.get("l1");
        assertEquals("0.1000", l1.get("hotUplift"));
        // 热销上调最多 10%：策略里把上浮配得更大也会被 hot_limit 截断。
        PricingPolicyService.Policy cappedPolicy = policy();
        cappedPolicy.hotUplift = new BigDecimal("0.30");
        cappedPolicy.hotMaxUplift = new BigDecimal("0.30");
        PricingEngine.Result capped = engine.evaluate(input("100", "80", 0, 12, List.of()), cappedPolicy);
        assertEquals("0.1000", ((Map<?, ?>) capped.explain.get("l1")).get("hotUplift"), "热销上浮不得超过 hot_limit 10%");
        assertEquals("110.00", PricingEngine.money(capped.l1));
    }

    @Test
    void lowMarginAfterDiscountGoesManual() {
        PricingPolicyService.Policy p = policy();
        PricingEngine.Input in = new PricingEngine.Input("CLOTHING", "ACCEPTABLE", new BigDecimal("125"),
                new BigDecimal("100"), null, 1, 0, 0, 0, List.of(), null);
        // base=125, ACCEPTABLE 0.85 → 106.25，毛利率 (106.25-100)/106.25=5.88% < 8%
        PricingEngine.Result r = engine.evaluate(in, p);
        assertEquals("106.25", PricingEngine.money(r.l1));
        assertTrue(r.flags.contains("LOW_MARGIN"));
        assertTrue(r.manual);
        assertEquals("LOW_MARGIN", r.reasonCode);
    }

    @Test
    void deviationOver30PercentSuspendsEvenIfModelSaysNormal() {
        // 原价 100，成本 112、目标毛利 20% → 基准 140（+40%），未限幅偏差 40% > 30% → 直接挂起转人工。
        PricingEngine.Result r = engine.evaluate(input("100", "112", 0, 0, List.of()), policy());
        assertEquals("140.00", PricingEngine.money(r.deterministic));
        assertTrue(r.flags.contains("DEVIATION_LIMIT"));
        assertTrue(r.manual);
        assertEquals("DEVIATION_LIMIT", r.reasonCode);
        Map<?, ?> det = (Map<?, ?>) r.explain.get("deterministic");
        assertEquals("0.4000", det.get("deviationFromCurrent"));
        assertEquals(true, det.get("deviationExceeded"));
        // 限幅后的试算价仍记录在 explain 中（15% 上限 → 115.00），但不会自动执行。
        assertEquals("115.00", PricingEngine.money(r.suggested));
        assertTrue(String.join("；", r.manualReasons).contains("偏差 40.0%"));
    }

    @Test
    void dailyCumulativeLimitClampsUpAdjustmentTo15Percent() {
        // 成本 93 → 基准 116.25，相对现价 100 偏差 16.25%（未超 30% 不挂起），限幅到 115.00。
        PricingEngine.Result r = engine.evaluate(input("100", "93", 0, 0, List.of()), policy());
        assertEquals("116.25", PricingEngine.money(r.deterministic));
        assertFalse(r.manual);
        assertEquals("115.00", PricingEngine.money(r.suggested));
        Map<?, ?> sm = (Map<?, ?>) r.explain.get("smoothing");
        assertEquals(true, sm.get("limited"));
        assertEquals("DAILY_UP_LIMIT", sm.get("limitedBy"));
        assertEquals("0.1500", sm.get("changeRate"));
    }

    @Test
    void hotAdjustmentAdditionalCapAt10Percent() {
        // 现价 106.25、成本 75+履约 5=80、基准 100? 用成本 80+履约 5=85 → 基准 106.25，热销 +10% → 116.875→116.88
        PricingPolicyService.Policy p = policy();
        p.fulfillCost = new BigDecimal("5");
        PricingEngine.Input in = new PricingEngine.Input("BOOK", "GOOD", new BigDecimal("106.25"),
                new BigDecimal("80"), null, 3, 0, 11, 11, List.of(), null);
        PricingEngine.Result r = engine.evaluate(in, p);
        assertEquals("106.25", PricingEngine.money(r.basePrice));
        assertEquals("116.88", PricingEngine.money(r.l1));
        assertTrue(r.flags.contains("HOT_SALE"));
        assertEquals("116.87", PricingEngine.money(r.suggested), "热销上调另限 10%，上界向下取整");
        assertTrue(new BigDecimal(((Map<?, ?>) r.explain.get("smoothing")).get("changeRate").toString())
                .compareTo(new BigDecimal("0.1000")) <= 0, "涨幅不得超过 10%");
        assertEquals("HOT_UP_LIMIT", ((Map<?, ?>) r.explain.get("smoothing")).get("limitedBy"));
    }

    @Test
    void coldStartFallsBackToPureRuleWhenSamplesInsufficient() {
        PricingEngine.Result r = engine.evaluate(input("100", "80", 0, 0, prices("90", "95", "100")), policy());
        assertTrue(r.coldStart);
        assertFalse(r.l2Applied);
        assertNull(r.l2);
        assertTrue(r.flags.contains("L2_COLD_START"));
        assertEquals("100.00", PricingEngine.money(r.deterministic));
        Map<?, ?> l2 = (Map<?, ?>) r.explain.get("l2");
        assertEquals(false, l2.get("applied"));
        assertEquals("RULE", l2.get("source"));
    }

    @Test
    void l2BlendUsesQuantilesAndWeight() {
        List<BigDecimal> hist = prices("90", "95", "100", "105", "110", "115", "120", "125", "130", "135", "140", "145");
        assertEquals("103.75", PricingEngine.money(PricingEngine.quantile(hist, 0.25)));
        assertEquals("117.50", PricingEngine.money(PricingEngine.quantile(hist, 0.50)));
        assertEquals("131.25", PricingEngine.money(PricingEngine.quantile(hist, 0.75)));
        PricingEngine.Result r = engine.evaluate(input("100", "80", 0, 0, hist), policy());
        assertTrue(r.l2Applied);
        assertFalse(r.coldStart);
        assertFalse(r.manual);
        // L1=100，P50=117.50，权重各 0.5 → 108.75
        assertEquals("108.75", PricingEngine.money(r.l2));
        assertEquals("108.75", PricingEngine.money(r.suggested));
        Map<?, ?> l2 = (Map<?, ?>) r.explain.get("l2");
        assertEquals("117.50", l2.get("p50"));
        assertEquals("0.5000", l2.get("weight"));
        assertEquals("BLEND", l2.get("source"));
    }

    @Test
    void l2IntervalConflictWithFloorPriceGoesManual() {
        // 成本 100 → L1=125、最低毛利底价 108.70；历史成交整体偏低 → 加权 108.00 < 底价 → 冲突转人工。
        List<BigDecimal> hist = prices("80", "82", "84", "86", "88", "90", "92", "94", "96", "98", "100", "102");
        PricingEngine.Result r = engine.evaluate(input("125", "100", 0, 0, hist), policy());
        assertEquals("125.00", PricingEngine.money(r.l1));
        assertEquals("108.70", PricingEngine.money(r.floorPrice));
        assertEquals("108.00", PricingEngine.money(r.l2));
        assertTrue(r.flags.contains("L2_FLOOR_CONFLICT"));
        assertTrue(r.manual);
        assertEquals("L2_FLOOR_CONFLICT", r.reasonCode);
    }

    @Test
    void missingCostAndNonPositiveCurrentPriceGoManual() {
        PricingEngine.Result noCost = engine.evaluate(input("100", null, 0, 0, List.of()), policy());
        assertTrue(noCost.manual);
        assertEquals("MISSING_COST", noCost.reasonCode);
        assertNull(noCost.suggested);
        assertEquals(false, ((Map<?, ?>) noCost.explain.get("l1")).get("available"));

        PricingEngine.Result zero = engine.evaluate(input("0", "80", 0, 0, List.of()), policy());
        assertTrue(zero.manual);
        assertTrue(zero.flags.contains("NON_POSITIVE_PRICE"));
    }

    @Test
    void quantileHandlesSingleAndEvenSamples() {
        assertEquals("10.00", PricingEngine.money(PricingEngine.quantile(prices("10"), 0.5)));
        assertEquals("15.00", PricingEngine.money(PricingEngine.quantile(prices("10", "20"), 0.5)));
        assertEquals("10.00", PricingEngine.money(PricingEngine.quantile(prices("10", "20"), 0.0)));
        assertEquals("20.00", PricingEngine.money(PricingEngine.quantile(prices("10", "20"), 1.0)));
    }

    @Test
    void dayOpenPriceUsedForDailyCumulativeLimit() {
        // 当日已从 100 下调到 95（dayOpen=100），再次建议降到 84 → 当日累计最低 85（100×0.85）。
        PricingEngine.Input in = new PricingEngine.Input("BOOK", "GOOD", new BigDecimal("95"),
                new BigDecimal("70"), null, 3, 0, 0, 0, List.of(), new BigDecimal("100"));
        PricingEngine.Result r = engine.evaluate(in, policy());
        // base=70/0.8=87.50 → 87.50 在 [85, 115] 内，不限幅
        assertEquals("87.50", PricingEngine.money(r.suggested));
        PricingEngine.Input lower = new PricingEngine.Input("BOOK", "GOOD", new BigDecimal("95"),
                new BigDecimal("66"), null, 3, 0, 0, 0, List.of(), new BigDecimal("100"));
        // base=66/0.8=82.50 → 低于当日下界 85 → 限幅到 85.00
        PricingEngine.Result r2 = engine.evaluate(lower, policy());
        assertEquals("85.00", PricingEngine.money(r2.suggested));
        assertEquals("DAILY_DOWN_LIMIT", ((Map<?, ?>) r2.explain.get("smoothing")).get("limitedBy"));
    }
}
