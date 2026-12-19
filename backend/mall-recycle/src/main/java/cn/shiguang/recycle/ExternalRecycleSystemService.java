package cn.shiguang.recycle;

/**
 * 外部图书回收系统适配层（遗留系统）。
 *
 * 提交回收单、查询回收状态。切换 mock/legacy 只改配置，见实现类。
 */
interface ExternalRecycleSystemService {

    /** 提交回收单到遗留系统，返回遗留系统的回收单号。 */
    String submitOrder(String orderNo, String channel);

    /** 查询遗留系统回收单状态。 */
    String queryStatus(String externalOrderNo);
}
