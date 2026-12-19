package cn.shiguang.ai;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;

/** mock 客户端行为：chat 回显、chatJson 按 schema 生成并通过校验。 */
class MockLlmClientTest {
    private final AiCallLogger logger = Mockito.mock(AiCallLogger.class);
    private final SensitiveWordFilter filter = Mockito.mock(SensitiveWordFilter.class);
    private final MockLlmClient client = new MockLlmClient(filter, logger);

    @Test
    void chatEchoesLastMessage() {
        var resp = client.chat("DEMO", new LlmClient.ChatRequest(
                List.of(new LlmClient.ChatMessage("user", "你好")), null, null));
        assertTrue(resp.content().contains("DEMO") && resp.content().contains("你好"), resp.content());
        assertEquals("mock", resp.provider());
        Mockito.verify(logger, Mockito.atLeastOnce()).log(Mockito.argThat(e -> e.mock()));
    }

    @Test
    void chatJsonFabricatesSchemaConformingJson() {
        Map<String, Object> schema = Map.of(
                "required", List.of("title"),
                "properties", Map.of("title", Map.of("type", "string")));
        @SuppressWarnings("unchecked")
        Map<String, Object> out = client.chatJson("DEMO",
                new LlmClient.ChatRequest(List.of(new LlmClient.ChatMessage("user", "提取标题")), null, null),
                Map.class, schema);
        assertNotNull(out.get("title"));
    }

    @Test
    void chatJsonHonorsDefaultsAndLowConfidenceHook() {
        Map<String, Object> schema = Map.of(
                "required", List.of("kind", "color", "colorConfidence"),
                "properties", Map.of(
                        "kind", Map.of("type", "string", "enum", List.of("外套", "上衣")),
                        "color", Map.of("type", "string", "default", "藏青"),
                        "colorConfidence", Map.of("type", "number", "default", 0.92)));
        @SuppressWarnings("unchecked")
        Map<String, Object> out = client.chatJson("GOODS_CLOTHING_ATTR",
                new LlmClient.ChatRequest(List.of(new LlmClient.ChatMessage("user",
                        "提取属性 [mock-low-confidence:color]")), null, null), Map.class, schema);
        assertEquals("外套", out.get("kind"));
        assertEquals("藏青", out.get("color"));
        assertEquals(0.35, ((Number) out.get("colorConfidence")).doubleValue(), 1e-6);
        assertTrue(Boolean.TRUE.equals(out.get("mock")));
    }

    @Test
    void contentScenesFabricateFromFactsWithinConstraints() {
        String facts = "{\"gradeLabel\":\"九成新\",\"bookTitle\":\"海边的旧书店\",\"author\":\"林间\","
                + "\"publisher\":\"拾光文艺出版社\",\"edition\":\"第2版\",\"flawDesc\":null,\"verifiedText\":\"林间；拾光文艺出版社；第2版\"}";
        LlmClient.ChatRequest req = new LlmClient.ChatRequest(
                List.of(new LlmClient.ChatMessage("user", "标题\n事实数据：" + facts)), null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> title = client.chatJson("GOODS_TITLE_BOOK", req, Map.class, ContentSchemas.titleSchema());
        String t = String.valueOf(title.get("title"));
        assertNotNull(t);
        assertTrue(t.length() <= 30, "标题超过 30 字：" + t);
        assertTrue(t.contains("九成新") && t.contains("海边的旧书店"), t);

        @SuppressWarnings("unchecked")
        Map<String, Object> desc = client.chatJson("GOODS_DESC_BOOK", req, Map.class, ContentSchemas.descSchema());
        String d = String.valueOf(desc.get("desc"));
        assertTrue(d.length() >= 150 && d.length() <= 250, "描述字数越界：" + d.length());
        assertTrue(d.contains("瑕疵披露"), d);

        String clothFacts = "{\"brand\":\"优衣库\",\"kind\":\"外套\",\"color\":\"深蓝\",\"material\":\"棉\",\"size\":\"M\","
                + "\"gradeLabel\":\"八成新\",\"flawDesc\":\"袖口轻微磨损\",\"missingAttrs\":[\"material\"],"
                + "\"candidates\":{\"material\":\"羊毛\"},\"hookClaim\":\"附赠精美书签\"}";
        LlmClient.ChatRequest creq = new LlmClient.ChatRequest(
                List.of(new LlmClient.ChatMessage("user", "描述\n事实数据：" + clothFacts)), null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> cdesc = client.chatJson("GOODS_DESC_CLOTHING", creq, Map.class, ContentSchemas.descSchema());
        String cd = String.valueOf(cdesc.get("desc"));
        assertTrue(cd.length() >= 150 && cd.length() <= 250, "服装描述字数越界：" + cd.length());
        assertTrue(cd.contains("附赠精美书签"), "mockClaim 钩子应写入描述");
    }

    @Test
    void chatJsonEmptyMessagesRejected() {
        assertThrows(cn.shiguang.common.BusinessException.class,
                () -> client.chat("DEMO", new LlmClient.ChatRequest(List.of(), null, null)));
    }
}
