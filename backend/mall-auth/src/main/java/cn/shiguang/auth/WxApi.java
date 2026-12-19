package cn.shiguang.auth;

import cn.shiguang.common.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

interface WxApi {
    record Session(String appid, String openid, String unionid, String key) {}
    Session exchange(String code);
}

/** 模拟身份只由服务端配置决定，临时 code 变化不创建新会员。 */
@Component
@Profile("local & !prod")
@ConditionalOnProperty(name="wx.mock", havingValue="true")
class MockWxApi implements WxApi {
    @Value("${wx.mock-account:demo-a}") String account;

    public Session exchange(String code) {
        return new Session("demo", account, null, "mock-session");
    }
}

@Component
@ConditionalOnProperty(name="wx.mock", havingValue="false", matchIfMissing=true)
class WeChatApi implements WxApi {
    private static final Logger log = LoggerFactory.getLogger(WeChatApi.class);
    private final RestClient client;
    private final String appid;
    private final String secret;
    private final String apiBase;

    WeChatApi(@Value("${wx.appid}") String appid, @Value("${wx.secret}") String secret,
              @Value("${wx.api-base:https://api.weixin.qq.com}") String apiBase) {
        if (appid.isBlank() || secret.isBlank()) throw new IllegalStateException("微信配置为空");
        this.appid = appid;
        this.secret = secret;
        this.apiBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        client = RestClient.builder().requestFactory(factory).build();
    }

    public Session exchange(String code) {
        JsonNode json;
        try {
            json = client.get().uri(apiBase + "/sns/jscode2session?appid={app}&secret={secret}&js_code={code}&grant_type=authorization_code",
                    appid, secret, code).retrieve().body(JsonNode.class);
        } catch (RuntimeException ignored) {
            // 上游异常可能含带密钥的 URL，不输出原始错误。
            throw new BusinessException(ErrorCode.WECHAT);
        }
        // 成功响应无 errcode 字段；失败响应 errcode 非 0（如 40029 无效 code、45011 频率限制）。
        int errcode = json == null ? -1 : json.path("errcode").asInt(0);
        if (errcode != 0) {
            if (json != null) log.warn("wx jscode2session errcode={} errmsg={}", errcode, json.path("errmsg").asText(null));
            throw new BusinessException(ErrorCode.WECHAT);
        }
        if (json.path("openid").asText("").isBlank() || json.path("session_key").asText("").isBlank())
            throw new BusinessException(ErrorCode.LOGIN);
        return new Session(appid, json.get("openid").asText(), json.path("unionid").asText(null),
                json.get("session_key").asText());
    }
}
