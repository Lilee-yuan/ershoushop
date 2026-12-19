package cn.shiguang.ai;

import java.math.BigDecimal;

/**
 * 外部行情适配器：提供市场参考价。
 * 生产实现可对接外部行情源；本地/mock 实现按策略配置的行情系数模拟涨跌（pricing_policy.market_factor）。
 */
public interface MarketPriceService {
    /**
     * @param productType   BOOK / CLOTHING
     * @param isbn          图书 ISBN（服装为空）
     * @param listPrice     图书定价（无则为空）
     * @param fallbackBase  兜底基数（当前售价）
     * @return 市场参考价，保留两位小数；无依据返回 null
     */
    BigDecimal referencePrice(String productType, String isbn, BigDecimal listPrice, BigDecimal fallbackBase);
}
