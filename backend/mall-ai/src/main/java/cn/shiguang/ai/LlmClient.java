package cn.shiguang.ai;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** LLM 接入抽象：业务代码只依赖本接口，禁止直接出现具体供应商 SDK/HTTP 调用。 */
public interface LlmClient {
    record ChatMessage(String role, String content) {}

    record ChatRequest(List<ChatMessage> messages, Double temperature, Integer maxTokens) {}

    record ChatResponse(String content, int promptTokens, int completionTokens,
                        String provider, String model, BigDecimal cost, String currency) {}

    /** 普通对话。scene 用于日志归类与成本统计。 */
    ChatResponse chat(String scene, ChatRequest request);

    /** 结构化输出：要求模型返回 JSON，按 schema 校验，失败自动带错误信息重试一次。 */
    <T> T chatJson(String scene, ChatRequest request, Class<T> type, Map<String, Object> schema);
}
