package cn.shiguang.common;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * 关键业务事件结构化 JSON 日志（logger=BIZ_EVENT，由 logback 单独输出到 logs/biz-events.log，便于检索审计）。
 * 四类事件：ai_call（AI 调用）、order_status（订单状态变更）、stock_change（库存变更）、price_change（价格变更）。
 * traceId 取自 MDC，可与同一次请求的普通日志串联。
 */
public final class BizLogger {
    private static final Logger BIZ = LoggerFactory.getLogger("BIZ_EVENT");

    private BizLogger() {}

    public static void event(String type, Map<String, Object> fields) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ts", Instant.now().toString());
        row.put("event", type);
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        if (traceId != null) row.put("traceId", traceId);
        if (fields != null) row.putAll(fields);
        BIZ.info(Json.write(row));
    }

    public static void aiCall(String scene, String provider, String model, boolean success, String cost,
                              String currency, Integer promptTokens, Integer completionTokens, Integer durationMs,
                              boolean mock, Long taskId, String promptVersion) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("scene", scene);
        f.put("provider", provider);
        f.put("model", model);
        f.put("success", success);
        f.put("cost", cost);
        f.put("currency", currency);
        f.put("promptTokens", promptTokens);
        f.put("completionTokens", completionTokens);
        f.put("durationMs", durationMs);
        f.put("mock", mock);
        f.put("taskId", taskId);
        f.put("promptVersion", promptVersion);
        event("ai_call", f);
    }

    public static void orderStatus(long orderId, String orderNo, String from, String to, String note) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("orderId", orderId);
        f.put("orderNo", orderNo);
        f.put("from", from);
        f.put("to", to);
        if (note != null) f.put("note", note);
        event("order_status", f);
    }

    public static void stockChange(Long productId, Long skuId, String itemCode, String action, int qty,
                                   Long orderItemId, String source) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("productId", productId);
        f.put("skuId", skuId);
        f.put("itemCode", itemCode);
        f.put("action", action);
        f.put("qty", qty);
        f.put("orderItemId", orderItemId);
        f.put("source", source);
        event("stock_change", f);
    }

    public static void priceChange(Long productId, Long skuId, String oldPrice, String newPrice,
                                   String trigger, Long taskId, String taskNo) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("productId", productId);
        f.put("skuId", skuId);
        f.put("oldPrice", oldPrice);
        f.put("newPrice", newPrice);
        f.put("trigger", trigger);
        f.put("taskId", taskId);
        f.put("taskNo", taskNo);
        event("price_change", f);
    }
}
