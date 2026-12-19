package cn.shiguang.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 小程序订阅消息推送。失败仅告警、绝不抛出：推送是交易主流程之外的附加触达，
 * 任何失败（网络 / errcode / 未配置模板）都不允许影响发货、退款、报价等核心链路。
 */
public interface WxNotify {
    /**
     * 发送订阅消息。
     * @param openid     会员 openid（商户 AppID 下）
     * @param templateId 微信小程序后台申请的订阅消息模板 ID，空白则跳过
     * @param data       模板字段 -> 值（键如 thing1/amount2，须与所选模板字段一致）
     * @param page       点击消息跳转的小程序页面路径（可带 query）
     */
    void send(String openid, String templateId, Map<String, String> data, String page);
}

/** 模拟推送：wx.mock=true 时仅打印日志，本地开发不依赖真实微信接口。 */
@Component
@Profile("local & !prod")
@ConditionalOnProperty(name = "wx.mock", havingValue = "true")
class MockWxNotify implements WxNotify {
    private static final Logger log = LoggerFactory.getLogger(MockWxNotify.class);

    @Override
    public void send(String openid, String templateId, Map<String, String> data, String page) {
        log.info("[mock订阅消息] openid={} templateId={} page={} data={}", openid, templateId, page, data);
    }
}

/**
 * 真实推送：access_token 缓存（提前 300 秒过期）+ 订阅消息发送接口；
 * 未配置模板 / 无 access_token / errcode 非 0 / 网络异常一律 warn 后跳过。
 */
@Component
@ConditionalOnProperty(name = "wx.mock", havingValue = "false", matchIfMissing = true)
class WxNotifyClient implements WxNotify {
    private static final Logger log = LoggerFactory.getLogger(WxNotifyClient.class);
    private final RestClient client;
    private final String appid;
    private final String secret;
    private final String apiBase;
    private final String state;
    private volatile String token;
    private volatile long tokenExpireAt;

    WxNotifyClient(@Value("${wx.appid:}") String appid, @Value("${wx.secret:}") String secret,
                   @Value("${wx.api-base:https://api.weixin.qq.com}") String apiBase,
                   @Value("${wx.subscribe.state:formal}") String state) {
        this.appid = appid;
        this.secret = secret;
        this.apiBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        this.state = state;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        client = RestClient.builder().requestFactory(factory).build();
    }

    /** 获取（并缓存）接口调用凭据；失败返回 null，由调用方跳过本次推送。 */
    private synchronized String accessToken() {
        long now = System.currentTimeMillis();
        if (token != null && now < tokenExpireAt) return token;
        if (appid.isBlank() || secret.isBlank()) {
            log.warn("wx.appid/wx.secret 未配置，跳过订阅消息推送");
            return null;
        }
        JsonNode json;
        try {
            json = client.get()
                    .uri(apiBase + "/cgi-bin/token?grant_type=client_credential&appid={app}&secret={secret}", appid, secret)
                    .retrieve().body(JsonNode.class);
        } catch (RuntimeException e) {
            log.warn("wx access_token 获取失败：{}", e.getMessage());
            return null;
        }
        if (json == null || json.path("access_token").asText("").isBlank()) {
            log.warn("wx access_token 响应异常 errcode={} errmsg={}",
                    json == null ? -1 : json.path("errcode").asInt(-1),
                    json == null ? "" : json.path("errmsg").asText(null));
            return null;
        }
        token = json.get("access_token").asText();
        tokenExpireAt = now + (json.path("expires_in").asLong(7200) - 300) * 1000;
        return token;
    }

    @Override
    public void send(String openid, String templateId, Map<String, String> data, String page) {
        if (openid == null || openid.isBlank() || templateId == null || templateId.isBlank()) {
            log.warn("订阅消息跳过：openid 或 templateId 缺失（templateId={}）", templateId);
            return;
        }
        if (data == null || data.isEmpty()) {
            log.warn("订阅消息跳过：data 为空（templateId={}）", templateId);
            return;
        }
        String token = accessToken();
        if (token == null) return;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("touser", openid);
        body.put("template_id", templateId);
        body.put("page", page);
        body.put("miniprogram_state", state);
        Map<String, Object> fields = new LinkedHashMap<>();
        data.forEach((k, v) -> fields.put(k, Map.of("value", v == null ? "" : v)));
        body.put("data", fields);
        try {
            JsonNode res = client.post()
                    .uri(apiBase + "/cgi-bin/message/subscribe/send?access_token={t}", token)
                    .header("Content-Type", "application/json")
                    .body(body).retrieve().body(JsonNode.class);
            int errcode = res == null ? -1 : res.path("errcode").asInt(0);
            if (errcode != 0) {
                log.warn("订阅消息发送失败 errcode={} errmsg={} templateId={} openid={}",
                        errcode, res == null ? "" : res.path("errmsg").asText(null), templateId, openid);
            }
        } catch (RuntimeException e) {
            log.warn("订阅消息发送异常 templateId={}：{}", templateId, e.getMessage());
        }
    }
}
