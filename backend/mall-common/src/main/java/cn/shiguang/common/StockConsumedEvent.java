package cn.shiguang.common;

/**
 * 库存消耗事件（订单支付成功、库存转为已售时发布）：用于成本批次按先进先出（FIFO）分摊出库成本并保留明细。
 * 发布与监听同步执行（同一事务），监听失败不影响主流程。
 */
public record StockConsumedEvent(long productId, Long skuId, String itemCode, int quantity, long orderItemId) {}
