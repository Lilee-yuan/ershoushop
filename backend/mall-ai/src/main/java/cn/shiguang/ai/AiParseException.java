package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;

/** 结构化输出在自动修复重试后仍不符合 JSON Schema 时抛出，统一映射为 AI_FAILED。 */
class AiParseException extends BusinessException {
    AiParseException(String detail) {
        super(ErrorCode.AI_FAILED, "AI 结构化输出校验失败：" + detail);
    }
}
