package cn.shiguang.ai;

import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 生产（ai.mock=false）行情适配器占位实现：不模拟行情涨跌，也不在未接入外部行情源时编造参考价。
 * 返回 null 时定价引擎仅以内部因子（成本/库龄/品相/动销）计算，市场参考价一栏留空；
 * 后续对接真实行情源时在此实现 {@link #referencePrice} 即可，无需改动定价主流程。
 */
@Component
@ConditionalOnProperty(name = "ai.mock", havingValue = "false")
class ExternalMarketPriceService implements MarketPriceService {
    @Override
    public BigDecimal referencePrice(String productType, String isbn, BigDecimal listPrice, BigDecimal fallbackBase) {
        return null;
    }
}
