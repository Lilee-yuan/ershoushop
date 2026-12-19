package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.*;

/**
 * OpenAI 兼容协议适配器（DeepSeek/豆包/通义/OpenAI 均可切换）。
 * 连接池由 JDK HttpClient 提供；连接超时 3s、读超时 60s；仅超时与 5xx 重试 2 次（指数退避）。
 * 每次尝试独立计费并落 ai_call_log；调用前按费用上限原子预占日预算，成功后按实际用量结算。
 */
@Component
@ConditionalOnProperty(name = "ai.mock", havingValue = "false", matchIfMissing = true)
class OpenAiCompatibleClient extends AbstractLlmClient {
    private static final int MAX_ATTEMPTS = 3;
    private final RestClient client;
    private final AiProviderConfigService configs;
    private final AiCallLogger logger;
    private final DailyBudgetService budget;

    OpenAiCompatibleClient(SensitiveWordFilter filter, AiProviderConfigService configs,
            AiCallLogger logger, DailyBudgetService budget) {
        super(filter);
        this.configs = configs;
        this.logger = logger;
        this.budget = budget;
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(60));
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    ChatResponse doChat(String scene, ChatRequest request) {
        return doChat(scene, request, false);
    }

    @Override
    ChatResponse doChatJson(String scene, ChatRequest request, Map<String, Object> schema) {
        return doChat(scene, request, true);
    }

    private ChatResponse doChat(String scene, ChatRequest request, boolean json) {
        var cfg = configs.pick();
        if (json && !cfg.capabilities().contains("json")) {
            throw new BusinessException(ErrorCode.AI_FAILED, "供应商模型未声明 JSON 输出能力");
        }
        String key = configs.resolveKey(cfg.keyRef());
        int maxTokens = request.maxTokens() == null ? 1024 : request.maxTokens();
        BigDecimal estimate = estimate(cfg, request, maxTokens);
        LocalDate today = LocalDate.now();
        budget.reserve(today, cfg.currency(), estimate);

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long start = System.nanoTime();
            try {
                ResponseEntity<JsonNode> resp = client.post().uri(cfg.baseUrl() + "/chat/completions")
                        .header("Authorization", "Bearer " + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(buildBody(cfg.model(), request, maxTokens, json))
                        .retrieve().toEntity(JsonNode.class);
                int status = resp.getStatusCode().value();
                JsonNode body = resp.getBody();
                if (status >= 500) throw new Retryable("HTTP " + status);
                if (body == null || body.path("choices").path(0).path("message").path("content").isMissingNode()) {
                    throw new Retryable("响应缺少 choices[0].message.content");
                }
                if (status >= 400) {
                    // 明确的请求错误（如鉴权失败），不会产生费用：释放预占并直接失败。
                    String detail = body.path("error").path("message").asText("HTTP " + status);
                    budget.settle(today, cfg.currency(), estimate, BigDecimal.ZERO);
                    logger.log(new AiCallLogger.Entry(scene, cfg.provider(), cfg.model(), null, null, null,
                            cfg.currency(), durationMs(start), false, detail, false));
                    throw new BusinessException(ErrorCode.AI_FAILED, "AI 上游拒绝请求：" + detail);
                }
                String content = body.path("choices").path(0).path("message").path("content").asText();
                int pt = body.path("usage").path("prompt_tokens").asInt(0);
                int ct = body.path("usage").path("completion_tokens").asInt(0);
                BigDecimal cost = cost(cfg, pt, ct);
                budget.settle(today, cfg.currency(), estimate, cost);
                logger.log(new AiCallLogger.Entry(scene, cfg.provider(), cfg.model(), pt, ct, cost,
                        cfg.currency(), durationMs(start), true, null, false));
                return new ChatResponse(content, pt, ct, cfg.provider(), cfg.model(), cost, cfg.currency());
            } catch (Retryable e) {
                logger.log(new AiCallLogger.Entry(scene, cfg.provider(), cfg.model(), null, null, null,
                        cfg.currency(), durationMs(start), false, e.getMessage(), false));
                if (attempt == MAX_ATTEMPTS) {
                    // 结果未知（可能已产生费用），保留预占待对账。
                    throw new BusinessException(ErrorCode.AI_FAILED, "AI 上游多次失败：" + e.getMessage());
                }
                sleep(500L * attempt);
            } catch (ResourceAccessException e) { // 连接/读超时
                logger.log(new AiCallLogger.Entry(scene, cfg.provider(), cfg.model(), null, null, null,
                        cfg.currency(), durationMs(start), false, "网络超时", false));
                if (attempt == MAX_ATTEMPTS) {
                    throw new BusinessException(ErrorCode.AI_FAILED, "AI 上游网络超时，请稍后重试");
                }
                sleep(500L * attempt);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    /** 失败重试退避，只作用于超时与 5xx。 */
    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.INTERNAL);
        }
    }

    /** 预占费用上限：按消息字符数/4 估算输入 token，输出按 maxTokens，取输入输出单价较高者。 */
    private BigDecimal estimate(AiProviderConfigService.Provider cfg, ChatRequest request, int maxTokens) {
        int chars = request.messages().stream().mapToInt(m -> m.content() == null ? 0 : m.content().length()).sum();
        long promptEst = Math.max(1, chars / 4);
        BigDecimal unit = cfg.inputRate().max(cfg.outputRate());
        return unit.multiply(BigDecimal.valueOf(promptEst + maxTokens))
                .divide(BigDecimal.valueOf(1000), 8, RoundingMode.HALF_UP);
    }

    /** 实际费用：输入输出 token 分别按各自单价计费，保留 8 位小数。 */
    private BigDecimal cost(AiProviderConfigService.Provider cfg, int pt, int ct) {
        return cfg.inputRate().multiply(BigDecimal.valueOf(pt))
                .add(cfg.outputRate().multiply(BigDecimal.valueOf(ct)))
                .divide(BigDecimal.valueOf(1000), 8, RoundingMode.HALF_UP);
    }

    private Map<String, Object> buildBody(String model, ChatRequest request, int maxTokens, boolean json) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", request.messages());
        if (request.temperature() != null) body.put("temperature", request.temperature());
        body.put("max_tokens", maxTokens);
        if (json) body.put("response_format", Map.of("type", "json_object"));
        return body;
    }

    private int durationMs(long start) {
        return (int) ((System.nanoTime() - start) / 1_000_000);
    }

    /** 可重试失败（5xx 或响应缺内容），与不可重试的业务异常区分。 */
    private static final class Retryable extends RuntimeException {
        Retryable(String message) { super(message); }
    }
}
