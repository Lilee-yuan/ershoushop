package cn.shiguang.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/**
 * 生产配置安全守卫（阶段十一）：在 prod profile 下于任何 Bean 创建之前校验最终生效配置，
 * 任一项不满足立即终止启动并列出全部违规项，避免「带病上线」：
 *  - 拒绝模拟微信登录、模拟支付、模拟 LLM、模拟 OCR、模拟旧系统/外部书库；
 *  - 拒绝演示管理员口令（DEMO_ADMIN_PASSWORD / demo.admin.password）；
 *  - 拒绝空/默认/开发 JWT 密钥、空或开发默认数据库口令、空 Redis 密码；
 *  - 拒绝生产开启 OpenAPI/Swagger 文档；
 *  - 拒绝 Actuator 与业务共用端口或暴露 health/prometheus/info 之外的端点。
 * 在 application-prod.yml 之后执行（LOWEST_PRECEDENCE），校验的是 profile 与环境变量合并后的最终值。
 */
public class ProdGuard implements EnvironmentPostProcessor, Ordered {
    private static final Set<String> ALLOWED_ENDPOINTS = Set.of("health", "prometheus", "info");

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        if (!env.acceptsProfiles(Profiles.of("prod"))) return;
        List<String> violations = new ArrayList<>();

        String jwt = env.getProperty("jwt.secret", "");
        if (jwt.isBlank() || jwt.length() < 32 || jwt.contains("dev-only"))
            violations.add("JWT_SECRET 必须显式配置为至少 32 位随机密钥（禁止空值、开发密钥或默认密钥）");

        if (env.getProperty("wx.mock", Boolean.class, Boolean.TRUE))
            violations.add("生产禁止 wx.mock=true（模拟微信登录）");
        else {
            if (env.getProperty("wx.appid", "").isBlank()) violations.add("生产真实微信登录必须配置 WX_APPID");
            if (env.getProperty("wx.secret", "").isBlank()) violations.add("生产真实微信登录必须配置 WX_SECRET");
        }
        if (env.getProperty("wxpay.mock", Boolean.class, Boolean.TRUE))
            violations.add("生产禁止 wxpay.mock=true（模拟支付）");
        else {
            if (env.getProperty("wxpay.mchid", "").isBlank() || env.getProperty("wxpay.appid", "").isBlank()
                    || env.getProperty("wxpay.serial-no", "").isBlank())
                violations.add("生产真实微信支付必须配置 WXPAY_MCHID / WXPAY_APPID / WXPAY_SERIAL_NO");
            String apiV3Key = env.getProperty("wxpay.api-v3-key", "");
            if (apiV3Key.getBytes(java.nio.charset.StandardCharsets.UTF_8).length != 32)
                violations.add("WXPAY_API_V3_KEY 必须为 32 字节 APIv3 密钥");
            if (env.getProperty("wxpay.private-key-path", "").isBlank())
                violations.add("生产真实微信支付必须配置 WXPAY_PRIVATE_KEY_PATH（商户 API 证书私钥文件）");
            if (!validCallback(env.getProperty("wxpay.notify-url", "")))
                violations.add("WXPAY_NOTIFY_URL 必须为正式 https 回调地址");
            if (!validCallback(env.getProperty("wxpay.refund-notify-url", "")))
                violations.add("WXPAY_REFUND_NOTIFY_URL 必须为正式 https 回调地址");
        }
        if (env.getProperty("ai.mock", Boolean.class, Boolean.FALSE))
            violations.add("生产禁止 ai.mock=true（模拟 LLM）");
        if (env.getProperty("ai.ocr.mock", Boolean.class, Boolean.TRUE))
            violations.add("生产禁止 ai.ocr.mock=true（模拟 OCR）");
        if (env.getProperty("recycle.external.mock", Boolean.class, Boolean.TRUE))
            violations.add("生产禁止 recycle.external.mock=true（模拟旧系统/外部书库）");

        if (!env.getProperty("demo.admin.password", "").isBlank())
            violations.add("生产禁止配置 DEMO_ADMIN_PASSWORD / demo.admin.password（演示管理员账号）");

        String dbPassword = env.getProperty("spring.datasource.password", "");
        if (dbPassword.isBlank() || "mall_local".equals(dbPassword))
            violations.add("生产数据库密码必须通过环境变量显式配置，禁止空值或开发默认口令");

        if (env.getProperty("spring.data.redis.password", "").isBlank())
            violations.add("生产 Redis 必须设置访问密码（REDIS_PASSWORD）");

        if (env.getProperty("springdoc.api-docs.enabled", Boolean.class, Boolean.TRUE))
            violations.add("生产必须关闭 OpenAPI 文档（springdoc.api-docs.enabled=false）");
        if (env.getProperty("springdoc.swagger-ui.enabled", Boolean.class, Boolean.TRUE))
            violations.add("生产必须关闭 Swagger UI（springdoc.swagger-ui.enabled=false）");

        String managementPort = env.getProperty("management.server.port", "");
        String serverPort = env.getProperty("server.port", "8080");
        if (managementPort.isBlank() || managementPort.equals(serverPort))
            violations.add("生产监控端点必须使用独立的内网管理端口（management.server.port 且不同于 server.port）");

        String exposure = env.getProperty("management.endpoints.web.exposure.include", "");
        if (exposure.isBlank())
            violations.add("生产必须显式限定 Actuator 暴露端点（仅 health,prometheus）");
        for (String raw : exposure.split(",")) {
            String ep = raw.trim();
            if (!ep.isEmpty() && !ALLOWED_ENDPOINTS.contains(ep))
                violations.add("生产 Actuator 仅允许暴露 health/prometheus/info，发现受限端点：" + ep);
        }

        if (!violations.isEmpty()) {
            throw new IllegalStateException("生产配置安全校验未通过（prod profile 拒绝模拟能力、演示账号、默认密钥与过度暴露的监控入口）：\n - "
                    + String.join("\n - ", violations));
        }
    }
    private static boolean validCallback(String value) {
        try {
            var uri = java.net.URI.create(value);
            String host = uri.getHost();
            return "https".equals(uri.getScheme()) && host != null && host.contains(".")
                    && !host.toLowerCase(java.util.Locale.ROOT).matches("(.+\\.)?example\\.(com|net|org)\\.?")
                    && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
