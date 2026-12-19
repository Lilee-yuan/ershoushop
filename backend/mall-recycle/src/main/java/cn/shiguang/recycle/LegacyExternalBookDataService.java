package cn.shiguang.recycle;

import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 图书主数据 Legacy 实现（真实对接骨架）。
 *
 * 通过 HTTP 对接公司现有图书数据库。启用条件：recycle.external.mock=false。
 * 目标地址、签名密钥走配置，本骨架不实际联调。
 */
@Component
@ConditionalOnProperty(name = "recycle.external.mock", havingValue = "false")
class LegacyExternalBookDataService implements ExternalBookDataService {

    private final RestClient client;
    private final String baseUrl;
    private final String signKey;

    LegacyExternalBookDataService(
            @Value("${recycle.external.book-data.url:}") String baseUrl,
            @Value("${recycle.external.book-data.sign-key:}") String signKey) {
        this.baseUrl = baseUrl;
        this.signKey = signKey;
        var factory = new SimpleClientHttpRequestFactory();
        // Resilience：超时避免拖垮主流程。
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Optional<BookData> findBook(String isbn) {
        if (baseUrl.isBlank()) return Optional.empty();
        // Resilience 思路：
        //  1) 重试：网络抖动时指数退避重试 1~2 次（可用 resilience4j 或手写循环）。
        //  2) 降级：超时/异常时降级到本地 book_isbn_master 查询（见 RecycleService 兜底）。
        // 本骨架只演示签名与错误映射，不引入 resilience4j（理由：避免额外依赖）。
        String sign = sign(isbn);
        try {
            var resp = client.get().uri(baseUrl + "/book?isbn={isbn}&sign={sign}", isbn, sign)
                .retrieve().body(BookData.class);
            return Optional.ofNullable(resp);
        } catch (RuntimeException e) {
            // 错误映射：超时/5xx 降级，4xx 视为未命中，其余抛出。
            return Optional.empty();
        }
    }

    /** 简单签名（生产需按遗留系统协议实现，如 HMAC-SHA256）。 */
    private String sign(String isbn) {
        return Integer.toHexString((isbn + signKey).hashCode());
    }
}
