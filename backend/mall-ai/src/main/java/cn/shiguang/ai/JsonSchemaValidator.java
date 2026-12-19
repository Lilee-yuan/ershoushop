package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** 轻量 JSON Schema 校验器：支持必填、类型（string/number/boolean/array/object）与枚举，满足阶段七结构化输出校验。 */
final class JsonSchemaValidator {
    private JsonSchemaValidator() {}

    /** 返回校验错误列表，为空表示通过。schema 为 null 时不校验。 */
    static List<String> validate(JsonNode node, Map<String, Object> schema) {
        if (schema == null) return List.of();
        List<String> errors = new ArrayList<>();
        Object requiredObj = schema.get("required");
        if (requiredObj instanceof Collection<?> required) {
            for (Object name : required) {
                String key = String.valueOf(name);
                if (node == null || !node.has(key)) errors.add("缺少必填字段 " + key);
            }
        }
        Object propsObj = schema.get("properties");
        if (propsObj instanceof Map<?, ?> props && node != null) {
            for (var e : props.entrySet()) {
                String key = String.valueOf(e.getKey());
                JsonNode v = node.get(key);
                if (v == null || v.isNull()) continue; // 非必填字段允许缺失
                if (e.getValue() instanceof Map<?, ?> def) {
                    String type = def.get("type") == null ? null : String.valueOf(def.get("type"));
                    if (type != null && !matches(v, type)) {
                        errors.add("字段 " + key + " 应为 " + type);
                    } else if (def.get("enum") instanceof Collection<?> en && !en.contains(String.valueOf(v.asText()))) {
                        errors.add("字段 " + key + " 取值不在枚举内：" + en);
                    }
                }
            }
        }
        return errors;
    }

    private static boolean matches(JsonNode v, String type) {
        return switch (type) {
            case "string" -> v.isTextual();
            case "number" -> v.isNumber();
            case "boolean" -> v.isBoolean();
            case "array" -> v.isArray();
            case "object" -> v.isObject();
            default -> true;
        };
    }
}
