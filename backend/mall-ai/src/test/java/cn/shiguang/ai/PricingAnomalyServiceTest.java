package cn.shiguang.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * L3 异常识别的边界行为：
 * - 正常调用时只按模型结果标记异常；
 * - 模型输出无效/调用失败/超时时必须转人工（anomaly=true, flags=[AI_INVALID]），暂停自动执行；
 * - 模型结果不参与价格计算（Outcome 不含任何价格字段）。
 */
class PricingAnomalyServiceTest {

    /** 仅提供 render 的模板服务桩，避免单测依赖数据库。 */
    private static class StubTemplates extends PromptTemplateService {
        StubTemplates() { super(null); }

        @Override
        String render(String scene, String name, Map<String, String> vars, String routingKey) {
            return "prompt:" + scene;
        }
    }

    @Test
    void invalidOutputPausesAutoExecutionAndGoesManual() {
        LlmClient broken = new LlmClient() {
            @Override
            public ChatResponse chat(String scene, ChatRequest request) { throw new IllegalStateException("timeout"); }

            @Override
            public <T> T chatJson(String scene, ChatRequest request, Class<T> type, Map<String, Object> schema) {
                throw new IllegalStateException("模型输出不符合 JSON Schema：缺少必填字段 anomaly");
            }
        };
        PricingAnomalyService service = new PricingAnomalyService(broken, new StubTemplates());
        PricingAnomalyService.Outcome out = service.analyze(Map.of("currentPrice", "100"), "BOOK_SKU:1");
        assertFalse(out.ok());
        assertTrue(out.anomaly(), "输出无效/超时必须视为异常转人工，暂停自动执行");
        assertEquals("HIGH", out.severity());
        assertTrue(out.flags().contains("AI_INVALID"));
        assertTrue(out.reason().contains("模型输出不符合"));
        assertEquals("HIGH", out.toMap().get("severity"));
    }

    @Test
    void validNormalResultDoesNotAddAnomaly() {
        LlmClient ok = new LlmClient() {
            @Override
            public ChatResponse chat(String scene, ChatRequest request) { throw new UnsupportedOperationException(); }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T chatJson(String scene, ChatRequest request, Class<T> type, Map<String, Object> schema) {
                assertEquals("PRICE_ANOMALY", scene);
                return (T) Map.of("anomaly", false, "severity", "NONE", "flags", List.of(),
                        "reason", "价格趋势平稳", "analysis", "可执行");
            }
        };
        PricingAnomalyService service = new PricingAnomalyService(ok, new StubTemplates());
        PricingAnomalyService.Outcome out = service.analyze(Map.of("currentPrice", "100"), "BOOK_SKU:1");
        assertTrue(out.ok());
        assertFalse(out.anomaly());
        assertEquals("NONE", out.severity());
        assertFalse(out.toMap().containsKey("suggestedPrice"), "L3 输出不得包含价格决策字段");
    }

    @Test
    void validAnomalyResultAddsFlagAndReason() {
        LlmClient flagged = new LlmClient() {
            @Override
            public ChatResponse chat(String scene, ChatRequest request) { throw new UnsupportedOperationException(); }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T chatJson(String scene, ChatRequest request, Class<T> type, Map<String, Object> schema) {
                return (T) Map.of("anomaly", true, "severity", "HIGH", "flags", List.of("FACTOR_CONFLICT"),
                        "reason", "热销标记与销量为0冲突", "analysis", "转人工核对");
            }
        };
        PricingAnomalyService service = new PricingAnomalyService(flagged, new StubTemplates());
        PricingAnomalyService.Outcome out = service.analyze(Map.of("hotSale", true, "sales30d", 0), "BOOK_SKU:2");
        assertTrue(out.ok());
        assertTrue(out.anomaly());
        assertEquals("HIGH", out.severity());
        assertTrue(out.flags().contains("FACTOR_CONFLICT"));
        assertNull(out.error());
    }
}
