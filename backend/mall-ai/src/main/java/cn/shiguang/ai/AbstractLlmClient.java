package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** 客户端公共骨架：敏感词双向校验、结构化输出 Schema 校验与一次自修复重试。供应商实现只负责发请求。 */
abstract class AbstractLlmClient implements LlmClient {
    final SensitiveWordFilter filter;

    AbstractLlmClient(SensitiveWordFilter filter) { this.filter = filter; }

    @Override
    public ChatResponse chat(String scene, ChatRequest request) {
        checkInput(request);
        ChatResponse resp = doChat(scene, request);
        filter.check(resp.content());
        return resp;
    }

    @Override
    public <T> T chatJson(String scene, ChatRequest request, Class<T> type, Map<String, Object> schema) {
        checkInput(request);
        ChatResponse resp = doChatJson(scene, request, schema);
        JsonNode node = parse(resp.content());
        List<String> errors = JsonSchemaValidator.validate(node, schema);
        if (node == null || !errors.isEmpty()) {
            // 带校验错误信息重试一次，让模型自修复。
            List<ChatMessage> messages = new ArrayList<>(request.messages());
            messages.add(new ChatMessage("user", "你的上一轮输出不符合 JSON Schema：" + errors
                    + "。请只输出符合要求的 JSON 对象，不要包含任何其他文字。"));
            resp = doChatJson(scene, new ChatRequest(messages, request.temperature(), request.maxTokens()), schema);
            node = parse(resp.content());
            errors = JsonSchemaValidator.validate(node, schema);
            if (node == null || !errors.isEmpty()) throw new AiParseException(String.join("；", errors));
        }
        filter.check(resp.content());
        return Json.mapper.convertValue(node, type);
    }

    private void checkInput(ChatRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID, "消息列表不能为空");
        }
        for (var m : request.messages()) filter.check(m.content());
    }

    private static JsonNode parse(String content) {
        if (content == null || content.isBlank()) return null;
        try { return Json.mapper.readTree(content); } catch (Exception e) { return null; }
    }

    /** 普通对话（含重试、计费、日志）。 */
    abstract ChatResponse doChat(String scene, ChatRequest request);

    /** JSON 结构化输出。schema 供 mock 脚本化生成与调用方校验使用。 */
    abstract ChatResponse doChatJson(String scene, ChatRequest request, Map<String, Object> schema);
}
