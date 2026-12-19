package cn.shiguang.common;

/**
 * 商品展示数据发生变更（发布、调价、库存预留/消耗/释放/退回、退款入库等）。
 * 监听方在事务提交后清理详情/列表/首页/热销缓存；事务回滚时不会失效。
 * productId <= 0 表示目录级变更（清列表与首页）。
 */
public record ProductChangedEvent(long productId) {}
