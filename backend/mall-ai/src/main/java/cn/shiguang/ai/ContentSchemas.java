package cn.shiguang.ai;

import java.util.*;

/** 阶段九内容生成的结构化输出 Schema（chatJson 校验 + mock 脚本化生成共用）。 */
final class ContentSchemas {
    private ContentSchemas() {}

    static Map<String, Object> titleSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("title", Map.of("type", "string"));
        props.put("used_fields", Map.of("type", "array"));
        props.put("claims", Map.of("type", "array"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("required", List.of("title", "used_fields", "claims"));
        schema.put("properties", props);
        return schema;
    }

    static Map<String, Object> descSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("desc", Map.of("type", "string"));
        props.put("used_fields", Map.of("type", "array"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("required", List.of("desc", "used_fields"));
        schema.put("properties", props);
        return schema;
    }

    static Map<String, Object> attrSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("candidates", Map.of("type", "object"));
        props.put("confidences", Map.of("type", "object"));
        props.put("evidence", Map.of("type", "object"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("required", List.of("candidates", "confidences", "evidence"));
        schema.put("properties", props);
        return schema;
    }
}
