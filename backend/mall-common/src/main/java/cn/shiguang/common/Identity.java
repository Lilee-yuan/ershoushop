package cn.shiguang.common;

/** 服务端验证后的身份，不从请求参数读取会员编号。 */
public record Identity(long id, String role, String sessionId) {}
