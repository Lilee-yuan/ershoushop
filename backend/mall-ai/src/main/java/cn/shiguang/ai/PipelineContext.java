package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.*;

/**
 * 管线执行上下文：输入、可持久化的中间状态（output_json.state）、步骤明细、调用预算。
 * 每次 LLM/OCR 调用都计入任务级调用次数与预估费用上限，跨重试累计，避免多层重试相乘。
 */
final class PipelineContext {
    final long taskId;
    final String taskType;
    final String sourceKey;
    final int inputVersion;
    final int attempt;
    final ObjectNode input;
    final ObjectNode state;
    final ArrayNode steps;
    int nextStepIndex;
    final LlmClient llm;
    final OcrClient ocrClient;
    final int maxCalls;
    final BigDecimal maxCost;
    final BigDecimal callCostEstimate;
    final boolean mock;

    PipelineContext(long taskId, String taskType, String sourceKey, int inputVersion, int attempt,
                    ObjectNode input, ObjectNode state, ArrayNode steps, int nextStepIndex,
                    LlmClient llm, OcrClient ocrClient, int maxCalls, BigDecimal maxCost,
                    BigDecimal callCostEstimate, boolean mock) {
        this.taskId = taskId;
        this.taskType = taskType;
        this.sourceKey = sourceKey;
        this.inputVersion = inputVersion;
        this.attempt = attempt;
        this.input = input;
        this.state = state;
        this.steps = steps;
        this.nextStepIndex = nextStepIndex;
        this.llm = llm;
        this.ocrClient = ocrClient;
        this.maxCalls = maxCalls;
        this.maxCost = maxCost;
        this.callCostEstimate = callCostEstimate;
        this.mock = mock;
    }

    // ---------- 输入 / 状态访问 ----------

    String inputText(String key) {
        JsonNode n = input.get(key);
        return n == null || n.isNull() ? null : n.asText();
    }

    List<String> imageUrls() {
        List<String> out = new ArrayList<>();
        JsonNode arr = input.get("imageUrls");
        if (arr != null && arr.isArray()) for (JsonNode n : arr) if (n != null && !n.isNull()) out.add(n.asText());
        return out;
    }

    String mode() {
        String m = inputText("mode");
        return m == null ? "" : m;
    }

    boolean isQcBackfill() { return "QC_BACKFILL".equals(mode()); }

    /** 人工修正值（REVIEW 后提交）：优先于模型/OCR 结果。 */
    String corrected(String key) {
        JsonNode c = state.path("corrected");
        JsonNode n = c.get(key);
        return n == null || n.isNull() || n.asText().isBlank() ? null : n.asText();
    }

    String stateText(String key) {
        JsonNode n = state.get(key);
        return n == null || n.isNull() ? null : n.asText();
    }

    void putState(String key, Object value) {
        state.set(key, Json.valueToTree(value));
    }

    /** 测试钩子：输入 mock 字段（如 mockLowConfidenceFields）原样读取。 */
    JsonNode inputNode(String key) { return input.get(key); }

    // ---------- 受控调用（计入次数与费用上限） ----------

    private void charge() {
        int calls = state.path("callCount").asInt(0) + 1;
        BigDecimal cost = new BigDecimal(state.path("costEstimate").asText("0")).add(callCostEstimate);
        if (calls > maxCalls) {
            throw new IllegalStateException("超出单任务调用总次数上限（" + maxCalls + "）");
        }
        if (cost.compareTo(maxCost) > 0) {
            throw new IllegalStateException("超出单任务预估费用上限（" + maxCost + "）");
        }
        state.put("callCount", calls);
        state.put("costEstimate", cost.toPlainString());
    }

    /** 结构化 LLM 调用：一律按 JSON Schema 校验（chatJson 内置），禁止裸文本入库。 */
    @SuppressWarnings("unchecked")
    Map<String, Object> chatJson(String scene, String prompt, Map<String, Object> schema) {
        charge();
        return llm.chatJson(scene, new LlmClient.ChatRequest(
                List.of(new LlmClient.ChatMessage("user", prompt)), 0.2, 1024), Map.class, schema);
    }

    OcrClient.OcrResult recognize(String imageUrl) {
        charge();
        return ocrClient.barcodeAndText(imageUrl);
    }
}
