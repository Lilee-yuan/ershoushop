package cn.shiguang.trade;

import com.fasterxml.jackson.databind.ObjectMapper;

/** 交易模块内共享的 JSON 序列化器。 */
final class Json {
    static final ObjectMapper mapper = new ObjectMapper();
    private Json() {}
}
