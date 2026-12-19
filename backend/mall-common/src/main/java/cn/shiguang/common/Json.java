package cn.shiguang.common;

import com.fasterxml.jackson.databind.ObjectMapper;

/** 公共模块 JSON 工具（缓存序列化、结构化业务日志）。 */
public final class Json {
    public static final ObjectMapper mapper = new ObjectMapper();

    private Json() {}

    public static String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }
}
