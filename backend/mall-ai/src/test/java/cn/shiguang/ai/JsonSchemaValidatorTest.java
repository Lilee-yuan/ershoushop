package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JsonSchemaValidatorTest {
    private static final Map<String, Object> SCHEMA = Map.of(
        "required", List.of("title", "grade"),
        "properties", Map.of(
            "title", Map.of("type", "string"),
            "grade", Map.of("type", "string", "enum", List.of("NEW", "LIKE_NEW", "GOOD")),
            "price", Map.of("type", "number")));

    private static JsonNode node(String json) throws Exception {
        return Json.mapper.readTree(json);
    }

    @Test
    void passWhenAllRequiredAndTypesMatch() throws Exception {
        var errors = JsonSchemaValidator.validate(node("{\"title\":\"测试\",\"grade\":\"GOOD\",\"price\":9.9}"), SCHEMA);
        assertTrue(errors.isEmpty(), errors::toString);
    }

    @Test
    void failWhenRequiredFieldMissing() throws Exception {
        var errors = JsonSchemaValidator.validate(node("{\"title\":\"测试\"}"), SCHEMA);
        assertTrue(errors.stream().anyMatch(e -> e.contains("grade")), errors::toString);
    }

    @Test
    void failWhenTypeMismatch() throws Exception {
        var errors = JsonSchemaValidator.validate(node("{\"title\":123,\"grade\":\"GOOD\"}"), SCHEMA);
        assertTrue(errors.stream().anyMatch(e -> e.contains("title") && e.contains("string")), errors::toString);
    }

    @Test
    void failWhenEnumViolated() throws Exception {
        var errors = JsonSchemaValidator.validate(node("{\"title\":\"x\",\"grade\":\"BROKEN\"}"), SCHEMA);
        assertTrue(errors.stream().anyMatch(e -> e.contains("grade") && e.contains("枚举")), errors::toString);
    }

    @Test
    void skipWhenSchemaNull() throws Exception {
        assertTrue(JsonSchemaValidator.validate(node("{\"a\":1}"), null).isEmpty());
    }
}
