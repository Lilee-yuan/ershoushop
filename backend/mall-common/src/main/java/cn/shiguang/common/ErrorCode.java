package cn.shiguang.common;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    INVALID(10001, "请求参数不正确", HttpStatus.BAD_REQUEST),
    LOGIN(10002, "请重新登录", HttpStatus.UNAUTHORIZED),
    FORBIDDEN(10003, "没有操作权限", HttpStatus.FORBIDDEN),
    MISSING(10004, "记录不存在", HttpStatus.NOT_FOUND),
    LIMITED(10005, "操作过于频繁，请稍后重试", HttpStatus.TOO_MANY_REQUESTS),
    CONFLICT(20001, "业务状态冲突", HttpStatus.CONFLICT),
    INTERNAL(50001, "服务暂时不可用", HttpStatus.INTERNAL_SERVER_ERROR),
    WECHAT(50002, "微信服务暂时不可用", HttpStatus.BAD_GATEWAY),
    AI_BUDGET(50003, "AI 日预算已用尽", HttpStatus.TOO_MANY_REQUESTS),
    AI_FAILED(50004, "AI 服务暂时不可用", HttpStatus.BAD_GATEWAY);

    final int code;
    final String message;
    final HttpStatus status;

    ErrorCode(int code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }
}
