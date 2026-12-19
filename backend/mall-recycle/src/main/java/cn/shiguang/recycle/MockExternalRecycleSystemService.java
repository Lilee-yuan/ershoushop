package cn.shiguang.recycle;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 图书回收系统 Mock 实现（默认启用）。
 *
 * 提交回收单返回模拟的遗留系统单号，状态查询返回模拟状态。
 * 切换真实遗留系统时设置 recycle.external.mock=false。
 */
@Component
@ConditionalOnProperty(name = "recycle.external.mock", havingValue = "true", matchIfMissing = true)
class MockExternalRecycleSystemService implements ExternalRecycleSystemService {

    private final Map<String, String> orders = new ConcurrentHashMap<>();

    @Override
    public String submitOrder(String orderNo, String channel) {
        String externalNo = "LEGACY-" + orderNo;
        orders.put(orderNo, "SUBMITTED");
        return externalNo;
    }

    @Override
    public String queryStatus(String externalOrderNo) {
        // 简化：按 externalNo 反查不到时返回 SUCCESS（模拟遗留系统已处理）。
        return "SUCCESS";
    }
}
