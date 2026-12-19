package cn.shiguang.product;

import com.fasterxml.jackson.databind.ObjectMapper;

/** 模块内共享的 JSON 序列化器。 */
final class Json {
    static final ObjectMapper mapper = new ObjectMapper();
    private Json() {}
}
