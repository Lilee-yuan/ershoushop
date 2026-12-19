package cn.shiguang.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 行情适配器 mock：以图书定价（或商品划线价 / 售价估算）为基数，乘以策略里的 market_factor 模拟行情涨跌。
 * market_factor > 1 表示行情上行，< 1 表示行情下行；可通过 PUT /api/admin/pricing/policy 调整。
 */
@Component
@ConditionalOnProperty(name = "ai.mock", havingValue = "true", matchIfMissing = true)
class MockMarketPriceService implements MarketPriceService {
    private final PricingPolicyService policyService;

    MockMarketPriceService(PricingPolicyService policyService) {
        this.policyService = policyService;
    }

    @Override
    public BigDecimal referencePrice(String productType, String isbn, BigDecimal listPrice, BigDecimal fallbackBase) {
        if (fallbackBase == null || fallbackBase.signum() <= 0) return null;
        BigDecimal factor = policyService.load().marketFactor;
        if (factor == null || factor.signum() <= 0) factor = BigDecimal.ONE;
        BigDecimal base;
        if ("BOOK".equals(productType)) {
            base = listPrice != null && listPrice.signum() > 0 ? listPrice : fallbackBase.multiply(new BigDecimal("2"));
        } else {
            // 服装无统一官方定价：以当前售价 × 1.6 作为新品参考基数。
            base = fallbackBase.multiply(new BigDecimal("1.6"));
        }
        return base.multiply(factor).setScale(2, RoundingMode.HALF_UP);
    }
}
