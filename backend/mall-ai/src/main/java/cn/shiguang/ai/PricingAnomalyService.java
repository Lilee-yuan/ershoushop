package cn.shiguang.ai;

import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * L3 LLM 层（辅助不决策）：异常识别（SCENE=PRICE_ANOMALY）。
 * 模型只做趋势分析与因子冲突识别，返回异常标记与理由；异常或输出无效/超时一律转人工复核，
 * 永远不会由模型修改价格、也不会解除确定性层的转人工标记。
 */
@Service
class PricingAnomalyService {
    private static final Logger log = LoggerFactory.getLogger(PricingAnomalyService.class);

    private final LlmClient llm;
    private final PromptTemplateService templates;

    PricingAnomalyService(LlmClient llm, PromptTemplateService templates) {
        this.llm = llm;
        this.templates = templates;
    }

    record Outcome(boolean ok, boolean anomaly, String severity, List<String> flags, String reason,
                   String analysis, String templateVersion, String error) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", ok);
            m.put("anomaly", anomaly);
            m.put("severity", severity);
            m.put("flags", flags);
            m.put("reason", reason);
            m.put("analysis", analysis);
            m.put("templateVersion", templateVersion);
            if (error != null) m.put("error", error);
            return m;
        }
    }

    /**
     * @param facts      定价事实（当前价、建议价、偏差、销量、成本、统计区间、冷启动等）
     * @param routingKey 模板灰度路由键（如 BOOK_SKU:{skuId}）
     */
    Outcome analyze(Map<String, Object> facts, String routingKey) {
        String templateVersion = null;
        try {
            String factsJson = Json.mapper.writeValueAsString(facts);
            String prompt = templates.render("PRICE_ANOMALY", "price_anomaly", Map.of("facts", factsJson), routingKey);
            templateVersion = AiTaskContext.templateVersion();
            @SuppressWarnings("unchecked")
            Map<String, Object> res = llm.chatJson("PRICE_ANOMALY",
                    new LlmClient.ChatRequest(List.of(new LlmClient.ChatMessage("user", prompt)), 0.1, 800),
                    Map.class, PricingSchemas.anomalySchema());
            boolean anomaly = Boolean.TRUE.equals(res.get("anomaly"));
            String severity = res.get("severity") == null ? (anomaly ? "MEDIUM" : "NONE") : String.valueOf(res.get("severity"));
            List<String> flags = new ArrayList<>();
            if (res.get("flags") instanceof Collection<?> c) for (Object o : c) flags.add(String.valueOf(o));
            String reason = res.get("reason") == null ? "" : String.valueOf(res.get("reason"));
            String analysis = res.get("analysis") == null ? "" : String.valueOf(res.get("analysis"));
            return new Outcome(true, anomaly, severity, flags, reason, analysis, templateVersion, null);
        } catch (Exception e) {
            // 超时/输出无效：暂停自动执行，由上层转人工（模型只能增加复核，不能放行）。
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (msg.length() > 300) msg = msg.substring(0, 300);
            log.warn("PRICE_ANOMALY 调用失败，转人工复核：{}", msg);
            return new Outcome(false, true, "HIGH", List.of("AI_INVALID"),
                    "模型输出无效或调用失败：" + msg, "模型结果不可用，暂停自动执行并转人工复核",
                    templateVersion, msg);
        } finally {
            AiTaskContext.clear();
        }
    }
}
