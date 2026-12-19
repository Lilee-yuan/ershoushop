package cn.shiguang.common;

/** 仅在已消耗的预留记录首次退回实物时同步发布。 */
public record StockReturnedEvent(long productId, long orderItemId) {}
