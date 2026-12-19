package cn.shiguang.recycle;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 回收价-销售价联动单测：覆盖积压下调、热销上调、组合与正常场景，并验证联动系数经回收定价引擎落到回收价。
 */
class RecycleLinkPolicyTest {
    private final RecycleLinkPolicy policy = new RecycleLinkPolicy();
    private final PricingRuleEngine engine = new PricingRuleEngine();

    private BigDecimal recyclePrice(int stock, int sales30) {
        RecycleLinkPolicy.Result link = policy.compute(stock, sales30, 4, 3);
        // 回收价 = 品类基础价 20 × GOOD 0.30 × 市场系数 1.0 × 联动系数
        return engine.price(new BigDecimal("20"), PricingRuleEngine.DEFAULT_GRADE_FACTORS, "GOOD",
                link.factor(), BigDecimal.ZERO, BigDecimal.ZERO);
    }

    @Test
    void overstockWithSlowSalesLowersRecycleCoefficient() {
        RecycleLinkPolicy.Result r = policy.compute(4, 0, 4, 3);
        assertEquals(new BigDecimal("0.85"), r.factor());
        assertTrue(r.reason().contains("库存积压"));
        // 正常 6.00 → 积压 5.10（下调 15%）
        assertEquals("6.00", engine.price(new BigDecimal("20"), PricingRuleEngine.DEFAULT_GRADE_FACTORS,
                "GOOD", BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO).toPlainString());
        assertEquals("5.10", recyclePrice(4, 0).toPlainString());
    }

    @Test
    void hotSalesWithLowStockRaisesRecycleCoefficient() {
        RecycleLinkPolicy.Result r = policy.compute(1, 3, 4, 3);
        assertEquals(new BigDecimal("1.05"), r.factor());
        assertTrue(r.reason().contains("动销良好"));
        // 6.00 × 1.05 = 6.30
        assertEquals("6.30", recyclePrice(1, 3).toPlainString());
    }

    @Test
    void overstockButHotKeepsNeutral() {
        RecycleLinkPolicy.Result r = policy.compute(5, 6, 4, 3);
        assertEquals(BigDecimal.ONE, r.factor());
        assertTrue(r.reason().contains("维持"));
        assertEquals("6.00", recyclePrice(5,6).toPlainString());
    }

    @Test
    void normalStockAndSalesKeepsNeutral() {
        RecycleLinkPolicy.Result r = policy.compute(2, 1, 4, 3);
        assertEquals(BigDecimal.ONE, r.factor());
        assertEquals("6.00", recyclePrice(2, 1).toPlainString());
    }

    @Test
    void nullFactorsAreTreatedAsZero() {
        RecycleLinkPolicy.Result r = policy.compute(null, null, 4, 3);
        assertEquals(BigDecimal.ONE, r.factor());
        assertEquals(0, r.stock());
        assertEquals(0, r.sales30());
    }

    @Test
    void overstockDiscountAppliesOnTopOfMarketFactorAndGrade() {
        // 市场系数 1.2、LIKE_NEW 0.45、联动 0.85：20 × 0.45 × 1.2 × 0.85 = 9.18
        RecycleLinkPolicy.Result link = policy.compute(6, 1, 4, 3);
        BigDecimal linkedMarket = new BigDecimal("1.2").multiply(link.factor()).setScale(4, java.math.RoundingMode.HALF_UP);
        BigDecimal price = engine.price(new BigDecimal("20"), PricingRuleEngine.DEFAULT_GRADE_FACTORS,
                "LIKE_NEW", linkedMarket, BigDecimal.ZERO, BigDecimal.ZERO);
        assertEquals("9.18", price.toPlainString());
    }

    @Test
    void thresholdsAreConfigurable() {
        // 自定义阈值：库存≥8 才算积压，近30天销量≥10 才算热销
        assertEquals(new BigDecimal("0.85"), policy.compute(8, 2, 8, 10).factor());
        assertEquals(new BigDecimal("1.05"), policy.compute(3, 10, 8, 10).factor());
        assertEquals(BigDecimal.ONE, policy.compute(8, 10, 8, 10).factor());
    }
}
