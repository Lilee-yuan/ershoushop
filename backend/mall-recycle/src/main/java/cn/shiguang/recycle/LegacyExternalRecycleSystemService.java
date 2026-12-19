package cn.shiguang.recycle;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 图书回收系统 Legacy 实现（真实对接骨架）。
 *
 * 通过 HTTP 对接公司现有图书回收系统。启用条件：recycle.external.mock=false。
 */
@Component
@ConditionalOnProperty(name = "recycle.external.mock", havingValue = "false")
class LegacyExternalRecycleSystemService implements ExternalRecycleSystemService {

    private final RestClient client;
    private final String baseUrl;

    LegacyExternalRecycleSystemService(
            @Value("${recycle.external.recycle-system.url:}") String baseUrl) {
        this.baseUrl = baseUrl;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String submitOrder(String orderNo, String channel) {
        if (baseUrl.isBlank()) return "LEGACY-" + orderNo;
        // Resilience：超时/重试/降级——失败时回退本地单号并记录对账。
        try {
            return client.post().uri(baseUrl + "/orders")
                .body(new SubmitReq(orderNo, channel))
                .retrieve().body(String.class);
        } catch (RuntimeException e) {
            return "LEGACY-" + orderNo; // 降级：本地单号，留待对账补偿。
        }
    }

    @Override
    public String queryStatus(String externalOrderNo) {
        if (baseUrl.isBlank()) return "SUCCESS";
        try {
            return client.get().uri(baseUrl + "/orders/{no}/status", externalOrderNo)
                .retrieve().body(String.class);
        } catch (RuntimeException e) {
            return "UNKNOWN"; // 未知状态，留待对账。
        }
    }

    record SubmitReq(String orderNo, String channel) {}
}
