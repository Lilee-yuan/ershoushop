package cn.shiguang.ai;

import java.util.*;

/** 阶段十 L3 结构化输出 Schema（异常识别）。 */
final class PricingSchemas {
    private PricingSchemas() {}

    static Map<String, Object> anomalySchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("anomaly", Map.of("type", "boolean"));
        props.put("severity", Map.of("type", "string", "enum", List.of("NONE", "LOW", "MEDIUM", "HIGH")));
        props.put("flags", Map.of("type", "array"));
        props.put("reason", Map.of("type", "string"));
        props.put("analysis", Map.of("type", "string"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("required", List.of("anomaly", "severity", "flags", "reason", "analysis"));
        schema.put("properties", props);
        return schema;
    }
}
