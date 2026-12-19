package cn.shiguang.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

/** 生产配置守卫单测：无需数据库，验证 prod profile 下缺省/危险配置被拒绝、合规配置放行、非 prod 不受影响。 */
class ProdGuardTest {
    private final ProdGuard guard = new ProdGuard();

    private static MockEnvironment env(String... keyValues) {
        MockEnvironment e = new MockEnvironment();
        for (int i = 0; i + 1 < keyValues.length; i += 2) e.setProperty(keyValues[i], keyValues[i + 1]);
        return e;
    }

    private static final Map<String, String> COMPLIANT = Map.ofEntries(
            Map.entry("jwt.secret", "prod-drill-9f2c41a7b8e64d0fa1c3e5b7d9f0a2c4e6b8d0f2"),
            Map.entry("wx.mock", "false"),
            Map.entry("wxpay.mock", "false"),
            Map.entry("ai.mock", "false"),
            Map.entry("ai.ocr.mock", "false"),
            Map.entry("recycle.external.mock", "false"),
            Map.entry("spring.datasource.password", "Str0ng-Prod-DB-Pass!"),
            Map.entry("spring.data.redis.password", "Str0ng-Prod-Redis-Pass!"),
            Map.entry("springdoc.api-docs.enabled", "false"),
            Map.entry("springdoc.swagger-ui.enabled", "false"),
            Map.entry("management.server.port", "8082"),
            Map.entry("server.port", "8080"),
            Map.entry("management.endpoints.web.exposure.include", "health,prometheus"),
            Map.entry("wx.appid", "wxappid000000001"),
            Map.entry("wx.secret", "real-wx-secret-placeholder"),
            Map.entry("wxpay.mchid", "1900000109"),
            Map.entry("wxpay.appid", "wxappid000000001"),
            Map.entry("wxpay.serial-no", "MERCHANTSERIAL0001"),
            Map.entry("wxpay.api-v3-key", "0123456789abcdef0123456789abcdef"),
            Map.entry("wxpay.private-key-path", "/run/secrets/apiclient_key.pem"),
            Map.entry("wxpay.notify-url", "https://api.merchant.test/api/pay/notify"),
            Map.entry("wxpay.refund-notify-url", "https://api.merchant.test/api/pay/refund-notify"));

    private static MockEnvironment withProfile(String profile, Map<String, String> props) {
        MockEnvironment e = new MockEnvironment();
        e.setActiveProfiles(profile);
        props.forEach(e::setProperty);
        return e;
    }

    @Test
    void prodRejectsUnsafeDefaults() {
        Map<String, String> unsafe = Map.of(
                "jwt.secret", "dev-only-jwt-secret-shiguang-local-2026-not-for-prod",
                "wx.mock", "true",
                "wxpay.mock", "true",
                "ai.mock", "true",
                "ai.ocr.mock", "true",
                "recycle.external.mock", "true",
                "demo.admin.password", "demo-pass",
                "spring.datasource.password", "mall_local",
                "springdoc.api-docs.enabled", "true",
                "management.endpoints.web.exposure.include", "health,info,metrics,prometheus,env");
        MockEnvironment e = withProfile("prod", unsafe);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(e, new SpringApplication()));
        String msg = ex.getMessage();
        assertTrue(msg.contains("JWT_SECRET"), msg);
        assertTrue(msg.contains("wx.mock=true"), msg);
        assertTrue(msg.contains("wxpay.mock=true"), msg);
        assertTrue(msg.contains("ai.mock=true"), msg);
        assertTrue(msg.contains("ai.ocr.mock=true"), msg);
        assertTrue(msg.contains("recycle.external.mock=true"), msg);
        assertTrue(msg.contains("DEMO_ADMIN_PASSWORD"), msg);
        assertTrue(msg.contains("数据库密码"), msg);
        assertTrue(msg.contains("Redis 必须设置访问密码"), msg);
        assertTrue(msg.contains("OpenAPI"), msg);
        assertTrue(msg.contains("Swagger UI"), msg);
        assertTrue(msg.contains("独立的内网管理端口"), msg);
        assertTrue(msg.contains("env"), msg);
    }

    @Test
    void prodRejectsBlankMandatorySecretsAndSharedPort() {
        MockEnvironment e = withProfile("prod", Map.of(
                "jwt.secret", "",
                "wx.mock", "false", "wxpay.mock", "false", "ai.mock", "false",
                "ai.ocr.mock", "false", "recycle.external.mock", "false",
                "springdoc.api-docs.enabled", "false", "springdoc.swagger-ui.enabled", "false",
                "server.port", "8080", "management.server.port", "8080"));
        String msg = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(e, new SpringApplication())).getMessage();
        assertTrue(msg.contains("JWT_SECRET"), msg);
        assertTrue(msg.contains("数据库密码"), msg);
        assertTrue(msg.contains("Redis 必须设置访问密码"), msg);
        assertTrue(msg.contains("独立的内网管理端口"), msg);
    }

    @Test
    void prodRejectsIncompleteRealChannelConfig() {
        Map<String, String> base = new java.util.HashMap<>(COMPLIANT);
        base.put("wx.appid", "");
        base.put("wx.secret", " ");
        base.put("wxpay.mchid", "");
        base.put("wxpay.api-v3-key", "too-short");
        base.put("wxpay.private-key-path", "");
        base.put("wxpay.notify-url", "http://api.shiguang.example.com/api/pay/notify");
        base.put("wxpay.refund-notify-url", "https://api.shiguang.example.com/api/pay/refund-notify");
        MockEnvironment e = withProfile("prod", base);
        String msg = assertThrows(IllegalStateException.class,
                () -> guard.postProcessEnvironment(e, new SpringApplication())).getMessage();
        assertTrue(msg.contains("WX_APPID"), msg);
        assertTrue(msg.contains("WX_SECRET"), msg);
        assertTrue(msg.contains("WXPAY_MCHID"), msg);
        assertTrue(msg.contains("WXPAY_API_V3_KEY"), msg);
        assertTrue(msg.contains("WXPAY_PRIVATE_KEY_PATH"), msg);
        assertTrue(msg.contains("WXPAY_NOTIFY_URL"), msg);
        assertTrue(msg.contains("WXPAY_REFUND_NOTIFY_URL"), msg);
    }

    @Test
    void prodAcceptsCompliantConfiguration() {
        MockEnvironment e = withProfile("prod", COMPLIANT);
        assertDoesNotThrow(() -> guard.postProcessEnvironment(e, new SpringApplication()));
    }

    @Test
    void nonProdProfileIsNotBlocked() {
        MockEnvironment e = env("spring.profiles.active", "local", "wx.mock", "true", "jwt.secret", "dev-only");
        e.setActiveProfiles("local");
        assertDoesNotThrow(() -> guard.postProcessEnvironment(e, new SpringApplication()));
    }
}
