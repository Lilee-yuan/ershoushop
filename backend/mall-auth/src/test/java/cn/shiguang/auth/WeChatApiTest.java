package cn.shiguang.auth;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 微信登录链路单测：使用 JDK HttpServer 模拟 jscode2session，验证真实适配器 WeChatApi 的请求参数、
 * 成功解析、errcode 报错、缺失字段与上游异常处理（不访问真实微信服务器）。
 */
class WeChatApiTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastQuery = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String responseBody = "{}";

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sns/jscode2session", (HttpExchange exchange) -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void exchangesCodeForSession() {
        responseBody = "{\"openid\":\"o-test-1\",\"session_key\":\"sk-test\",\"unionid\":\"u-test\"}";
        WeChatApi api = new WeChatApi("wxappid0001", "secret0001", baseUrl);
        WxApi.Session s = api.exchange("code-123");
        assertEquals("wxappid0001", s.appid());
        assertEquals("o-test-1", s.openid());
        assertEquals("u-test", s.unionid());
        assertEquals("sk-test", s.key());
        String q = lastQuery.get();
        assertTrue(q.contains("appid=wxappid0001"), q);
        assertTrue(q.contains("secret=secret0001"), q);
        assertTrue(q.contains("js_code=code-123"), q);
        assertTrue(q.contains("grant_type=authorization_code"), q);
    }

    @Test
    void mapsErrcodeToWechatError() {
        responseBody = "{\"errcode\":40029,\"errmsg\":\"invalid code\"}";
        WeChatApi api = new WeChatApi("wxappid0001", "secret0001", baseUrl);
        BusinessException e = assertThrows(BusinessException.class, () -> api.exchange("bad-code"));
        assertEquals(ErrorCode.WECHAT, e.code());
        assertFalse(String.valueOf(e.getMessage()).contains("secret0001"));
    }

    @Test
    void rejectsIncompleteSessionPayload() {
        responseBody = "{\"openid\":\"o-test-1\"}";
        WeChatApi api = new WeChatApi("wxappid0001", "secret0001", baseUrl);
        BusinessException e = assertThrows(BusinessException.class, () -> api.exchange("code-123"));
        assertEquals(ErrorCode.LOGIN, e.code());
    }

    @Test
    void mapsUpstreamFailureToWechatErrorWithoutLeakingSecret() {
        status = 500;
        responseBody = "{\"errmsg\":\"system error\"}";
        WeChatApi api = new WeChatApi("wxappid0001", "secret0001", baseUrl);
        BusinessException e = assertThrows(BusinessException.class, () -> api.exchange("code-123"));
        assertEquals(ErrorCode.WECHAT, e.code());
        assertFalse(String.valueOf(e.getMessage()).contains("secret0001"));
    }

    @Test
    void requiresNonBlankCredentials() {
        assertThrows(IllegalStateException.class, () -> new WeChatApi("", "secret", baseUrl));
        assertThrows(IllegalStateException.class, () -> new WeChatApi("wxappid", " ", baseUrl));
    }
}
