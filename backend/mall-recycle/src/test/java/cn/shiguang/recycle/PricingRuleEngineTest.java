package cn.shiguang.recycle;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 回收定价规则引擎单元测试：覆盖不同品类/品相/行情系数组合。 */
class PricingRuleEngineTest {

    private final PricingRuleEngine engine = new PricingRuleEngine();

    private BigDecimal price(String grade, BigDecimal base, BigDecimal market,
                             BigDecimal boost, BigDecimal discount) {
        return engine.price(base, PricingRuleEngine.DEFAULT_GRADE_FACTORS, grade, market, boost, discount);
    }

    @Test
    void newBookAtBase() {
        // 全新 × 0.60 × 1.0 = 12.00
        assertEquals(new BigDecimal("12.00"),
            price("NEW", new BigDecimal("20"), BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    @Test
    void goodBookAtBase() {
        // 品相良好 × 0.30 × 1.0 = 6.00
        assertEquals(new BigDecimal("6.00"),
            price("GOOD", new BigDecimal("20"), BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    @Test
    void acceptableBookAtBase() {
        // 可接受 × 0.15 × 1.0 = 3.00
        assertEquals(new BigDecimal("3.00"),
            price("ACCEPTABLE", new BigDecimal("20"), BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO));
    }

    @Test
    void marketFactorBoost() {
        // 全新 × 0.60 × 1.2 = 14.40
        assertEquals(new BigDecimal("14.40"),
            price("NEW", new BigDecimal("20"), new BigDecimal("1.2"), BigDecimal.ZERO, BigDecimal.ZERO));
    }

    @Test
    void marketFactorCut() {
        // 全新 × 0.60 × 0.8 = 9.60
        assertEquals(new BigDecimal("9.60"),
            price("NEW", new BigDecimal("20"), new BigDecimal("0.8"), BigDecimal.ZERO, BigDecimal.ZERO));
    }

    @Test
    void inShelfPriceBoost() {
        // 全新 × 0.60 × 1.0 × (1+0.10) = 13.20
        assertEquals(new BigDecimal("13.20"),
            price("NEW", new BigDecimal("20"), BigDecimal.ONE, new BigDecimal("0.10"), BigDecimal.ZERO));
    }

    @Test
    void slowStockDiscount() {
        // 全新 × 0.60 × 1.0 × (1-0.10) = 10.80
        assertEquals(new BigDecimal("10.80"),
            price("NEW", new BigDecimal("20"), BigDecimal.ONE, BigDecimal.ZERO, new BigDecimal("0.10")));
    }

    @Test
    void boostAndDiscountCombined() {
        // 全新 × 0.60 × 1.0 × (1+0.10-0.10) = 12.00
        assertEquals(new BigDecimal("12.00"),
            price("NEW", new BigDecimal("20"), BigDecimal.ONE, new BigDecimal("0.10"), new BigDecimal("0.10")));
    }

    @Test
    void bookAdjustmentTriggersBoost() {
        BigDecimal[] adj = engine.bookAdjustment(new BigDecimal("20"), 1,
            new BigDecimal("15"), new BigDecimal("0.10"), 3, new BigDecimal("0.10"));
        assertEquals(new BigDecimal("0.10"), adj[0]); // 售价高触发上浮
        assertEquals(BigDecimal.ZERO, adj[1]);        // 库存低不触发下调
    }

    @Test
    void bookAdjustmentTriggersDiscount() {
        BigDecimal[] adj = engine.bookAdjustment(new BigDecimal("10"), 5,
            new BigDecimal("15"), new BigDecimal("0.10"), 3, new BigDecimal("0.10"));
        assertEquals(BigDecimal.ZERO, adj[0]);        // 售价低不上浮
        assertEquals(new BigDecimal("0.10"), adj[1]); // 库存高触发下调
    }
}
