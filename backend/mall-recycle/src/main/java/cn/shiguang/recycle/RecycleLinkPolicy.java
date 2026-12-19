package cn.shiguang.recycle;

import java.math.BigDecimal;

/**
 * 回收-销售定价联动策略（纯函数，便于单测）：
 * 读取最新已完成周期的销售定价因子快照（同 ISBN / 同服装品类的库存量与近 30 天净销量），
 * 得到回收行情联动系数：
 * - 库存积压且动销不足 → 系数 0.85（回收价下调 15%，抑制继续回收积压书/款）；
 * - 动销良好且库存不高 → 系数 1.05（回收价上调 5%，保障热销货源）；
 * - 库存偏高但动销良好，或库存与动销均正常 → 维持 1.00。
 */
final class RecycleLinkPolicy {
    static final BigDecimal OVERSTOCK_FACTOR = new BigDecimal("0.85");
    static final BigDecimal HOT_FACTOR = new BigDecimal("1.05");

    record Result(BigDecimal factor, String reason, int stock, int sales30) {}

    Result compute(Integer stock, Integer sales30, int overstockStock, int hotSales) {
        int s = stock == null ? 0 : stock;
        int q = sales30 == null ? 0 : sales30;
        int over = Math.max(1, overstockStock);
        int hot = Math.max(1, hotSales);
        if (s >= over && q < hot) {
            return new Result(OVERSTOCK_FACTOR, "库存积压（库存 " + s + " ≥ " + over + "）且近30天销量 " + q + " < " + hot + "，回收系数 ×0.85", s, q);
        }
        if (s < over && q >= hot) {
            return new Result(HOT_FACTOR, "动销良好（近30天销量 " + q + " ≥ " + hot + "）且库存 " + s + " < " + over + "，回收系数 ×1.05", s, q);
        }
        if (s >= over) {
            return new Result(BigDecimal.ONE, "库存偏高（" + s + "）但动销良好（近30天销量 " + q + "），回收系数维持 1.0", s, q);
        }
        return new Result(BigDecimal.ONE, "库存（" + s + "）与近30天销量（" + q + "）均正常，回收系数维持 1.0", s, q);
    }
}
