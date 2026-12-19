package cn.shiguang.recycle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 回收定价规则引擎（纯函数化，便于单元测试）。
 *
 * 规则结构：品类基础价 × 品相系数 × 市场行情系数。
 * 图书特例：ISBN 在架同款售价高 → 回收价上浮；滞销库存多 → 回收价下调。
 *
 * 所有金额计算统一 BigDecimal，四舍五入保留两位。
 */
@Component
final class PricingRuleEngine {

    /** 品相 → 品相系数。grade_factors JSON 反序列化后传入。 */
    static final Map<String, BigDecimal> DEFAULT_GRADE_FACTORS = Map.of(
        "NEW", new BigDecimal("0.60"),
        "LIKE_NEW", new BigDecimal("0.45"),
        "GOOD", new BigDecimal("0.30"),
        "ACCEPTABLE", new BigDecimal("0.15")
    );

    private static final int SCALE = 2;

    /**
     * 计算单一明细的回收价。
     *
     * @param basePrice      品类基础回收价
     * @param gradeFactors   品相系数表（grade → factor）
     * @param grade          品相
     * @param marketFactor   市场行情系数（如 1.0、1.2、0.8）
     * @param bookBoost      图书特例上浮比例（在架售价高时 >0，如 0.1 表示上浮 10%）
     * @param bookDiscount   图书特例下调比例（滞销库存多时 >0，如 0.1 表示下调 10%）
     * @return 计算出的回收价
     */
    BigDecimal price(BigDecimal basePrice, Map<String, BigDecimal> gradeFactors, String grade,
                     BigDecimal marketFactor, BigDecimal bookBoost, BigDecimal bookDiscount) {
        BigDecimal factor = gradeFactors.getOrDefault(grade, BigDecimal.ZERO);
        BigDecimal result = basePrice
            .multiply(factor)
            .multiply(marketFactor)
            .multiply(BigDecimal.ONE.add(bookBoost).subtract(bookDiscount));
        return result.setScale(SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 计算图书的回收上浮/下调系数。
     *
     * @param inShelfPrice    该 ISBN 在架同款当前最高售价（无在架则为 null）
     * @param stockQty        该 ISBN 在架总库存（滞销判定依据）
     * @param boostThreshold  售价高于此值触发上浮
     * @param boostFactor     上浮比例
     * @param stockThreshold  库存高于此值视为滞销
     * @param discountFactor  下调比例
     * @return [boost, discount] 两个比例（均 >= 0）
     */
    BigDecimal[] bookAdjustment(BigDecimal inShelfPrice, int stockQty,
                                BigDecimal boostThreshold, BigDecimal boostFactor,
                                int stockThreshold, BigDecimal discountFactor) {
        BigDecimal boost = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        if (inShelfPrice != null && inShelfPrice.compareTo(boostThreshold) >= 0) {
            boost = boostFactor;
        }
        if (stockQty >= stockThreshold) {
            discount = discountFactor;
        }
        return new BigDecimal[]{boost, discount};
    }
}
