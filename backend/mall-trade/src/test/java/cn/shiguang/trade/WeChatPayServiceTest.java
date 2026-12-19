package cn.shiguang.trade;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 微信支付 V3 实现单测：使用自签测试证书 + 本地 HttpServer 模拟微信 APIv3。
 * 覆盖：请求签名头、应答验签、JSAPI 调起签名、平台证书下载与解密、回调验签/解密/防重放、退款/查单/关单。
 * 临时密钥与自签证书由 JDK 生成，测试结束后由 JUnit 清理。
 */
class WeChatPayServiceTest {
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String MCHID = "1900000109";
    private static final String APPID = "wxappid000000001";
    private static final String MERCHANT_SERIAL = "MERCHANTSERIAL0001";
    private static final String CERT_NONCE = "0123456789ab";
    private static final String NOTIFY_URL = "https://api.example.test/api/pay/notify";
    private static final String REFUND_NOTIFY_URL = "https://api.example.test/api/pay/refund-notify";

    @TempDir
    static Path tmp;

    private static PrivateKey merchantKey;
    private static PrivateKey platformKey;
    private static String platformSerial;
    private static PublicKey merchantPublicKey;
    private static String platformCertPath;
    private static String merchantKeyPath;

    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastPathAndQuery = new AtomicReference<>();
    private volatile boolean authValid;
    private volatile boolean signWithWrongKey = false;

    @BeforeAll
    static void testKeys() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        merchantKey = pair.getPrivate();
        merchantPublicKey = pair.getPublic();
        merchantKeyPath = pem("merchant.pem", "PRIVATE KEY", merchantKey.getEncoded());

        // 平台桩需要 X.509 证书。使用运行测试的 JDK，避免依赖 OpenSSL 或私有 JDK API。
        String executable = java.io.File.separatorChar == '\\' ? "keytool.exe" : "keytool";
        Path store = tmp.resolve("platform.p12");
        String password = UUID.randomUUID().toString();
        var tool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", "platform", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=Local Payment Test", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", store.toString(), "-storepass", password, "-noprompt").redirectErrorStream(true).start();
        if (!tool.waitFor(30, TimeUnit.SECONDS)) {
            tool.destroyForcibly();
            fail("keytool 生成临时证书超时");
        }
        assertEquals(0, tool.exitValue(), new String(tool.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        var keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
        platformKey = (PrivateKey) keys.getKey("platform", password.toCharArray());
        var cert = (X509Certificate) keys.getCertificate("platform");
        platformSerial = WxPayCrypto.serialOf(cert);
        platformCertPath = pem("platform.pem", "CERTIFICATE", cert.getEncoded());
    }

    private static String pem(String name, String label, byte[] data) throws IOException {
        String encoded = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(data);
        return Files.writeString(tmp.resolve(name),
                "-----BEGIN " + label + "-----\n" + encoded + "\n-----END " + label + "-----\n").toString();
    }

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    // ---------- 测试 ----------

    @Test
    void prepaySignsRequestAndVerifiesResponse() {
        WeChatPayService service = service(platformCertPath);
        WxPayService.Prepay pre = service.prepay("P2026121600001", new BigDecimal("10.00"), "openid-test-1", "拾光集订单 O1");

        assertEquals("wx2026prepay0001", pre.prepayId());
        assertTrue(authValid, "请求 Authorization 签名应被服务端验签通过");
        assertTrue(lastAuthHeader.get().contains("mchid=\"" + MCHID + "\""));
        assertTrue(lastAuthHeader.get().contains("serial_no=\"" + MERCHANT_SERIAL + "\""));
        assertEquals("/v3/pay/transactions/jsapi", lastPathAndQuery.get());
        JsonNode sent = read(lastBody.get());
        assertEquals(APPID, sent.path("appid").asText());
        assertEquals(MCHID, sent.path("mchid").asText());
        assertEquals("P2026121600001", sent.path("out_trade_no").asText());
        assertEquals(NOTIFY_URL, sent.path("notify_url").asText());
        assertEquals(1000, sent.path("amount").path("total").asInt());
        assertEquals("CNY", sent.path("amount").path("currency").asText());
        assertEquals("openid-test-1", sent.path("payer").path("openid").asText());

        Map<String, Object> params = pre.params();
        assertEquals(APPID, params.get("appId"));
        assertEquals("prepay_id=wx2026prepay0001", params.get("package"));
        assertEquals("RSA", params.get("signType"));
        String message = params.get("appId") + "\n" + params.get("timeStamp") + "\n" + params.get("nonceStr")
                + "\n" + params.get("package") + "\n";
        assertTrue(WxPayCrypto.verify(message, String.valueOf(params.get("paySign")), merchantPublicKey));
    }

    @Test
    void repayParamsReusesPrepayIdAndSigns() {
        WeChatPayService service = service(platformCertPath);
        Map<String, Object> params = service.repayParams("wx-reuse-001");
        assertEquals("prepay_id=wx-reuse-001", params.get("package"));
        String message = params.get("appId") + "\n" + params.get("timeStamp") + "\n" + params.get("nonceStr")
                + "\n" + params.get("package") + "\n";
        assertTrue(WxPayCrypto.verify(message, String.valueOf(params.get("paySign")), merchantPublicKey));
    }

    @Test
    void verifiesAndDecryptsTransactionAndRefundNotify() {
        WeChatPayService service = service(platformCertPath);

        String ts = now();
        String txnBody = notifyBody("TRANSACTION.SUCCESS", "transaction", successfulTrade());
        WxPayService.ChannelResult txn = service.verifyNotify(txnBody, ts, "nonceA", signNotify(ts, "nonceA", txnBody),
                platformSerial.toLowerCase(Locale.ROOT));
        assertFalse(txn.isRefund());
        assertTrue(txn.success());
        assertEquals("P2026121600001", txn.payNo());
        assertEquals("4200002026", txn.transactionNo());
        assertEquals(1000L, txn.totalCents());

        String refundBody = notifyBody("REFUND.SUCCESS", "refund",
                "{\"mchid\":\"" + MCHID + "\",\"out_trade_no\":\"P2026121600001\",\"out_refund_no\":\"R2026121600001\",\"refund_status\":\"SUCCESS\",\"transaction_id\":\"4200002026\"}");
        WxPayService.ChannelResult refund = service.verifyNotify(refundBody, ts, "nonceB", signNotify(ts, "nonceB", refundBody), platformSerial);
        assertTrue(refund.isRefund());
        assertTrue(refund.success());
        assertEquals("R2026121600001", refund.refundNo());
        assertEquals("SUCCESS", refund.state());
    }

    @Test
    void rejectsSignedNotificationForWrongMerchantOrInvalidPayment() {
        var service = service(platformCertPath);
        String ts = now();
        for (String json : new String[]{successfulTrade().replace(MCHID, "wrongMerchant"),
                successfulTrade().replace(APPID, "wrongApp"), successfulTrade().replace("CNY", "USD"),
                successfulTrade().replace("4200002026", "")}) {
            var body = notifyBody("TRANSACTION.SUCCESS", "transaction", json);
            assertThrows(BusinessException.class,
                    () -> service.verifyNotify(body, ts, "nonceA", signNotify(ts, "nonceA", body), platformSerial));
        }
    }

    @Test
    void queryMustMatchOrderAndBeSignedAndRefundNotFoundIsExplicit() {
        var service = service(platformCertPath);
        assertThrows(BusinessException.class, () -> service.queryTradeState("wrong-order"));
        assertThrows(BusinessException.class, () -> service.queryTradeState("unsigned"));
        assertEquals("NOT_FOUND", service.queryRefund("unknown-refund"));
        assertEquals("PROCESSING", service.queryRefund("R1"));
    }

    @Test
    void rejectsTamperedExpiredAndUnknownSerialNotify() {
        WeChatPayService service = service(platformCertPath);
        String body = notifyBody("TRANSACTION.SUCCESS", "transaction",
                "{\"out_trade_no\":\"P1\",\"transaction_id\":\"T1\",\"trade_state\":\"SUCCESS\"}");
        String ts = now();
        String sig = signNotify(ts, "nonceA", body);

        BusinessException tampered = assertThrows(BusinessException.class,
                () -> service.verifyNotify(body.replace("EV-2026121600001", "EV-TAMPERED"), ts, "nonceA", sig, platformSerial));
        assertEquals(ErrorCode.WECHAT, tampered.code());
        assertTrue(tampered.getMessage().contains("签名校验失败"), tampered.getMessage());

        String oldTs = String.valueOf(Instant.now().getEpochSecond() - 600);
        BusinessException expired = assertThrows(BusinessException.class,
                () -> service.verifyNotify(body, oldTs, "nonceA", signNotify(oldTs, "nonceA", body), platformSerial));
        assertEquals(ErrorCode.WECHAT, expired.code());
        assertTrue(expired.getMessage().contains("时间戳"), expired.getMessage());

        BusinessException unknown = assertThrows(BusinessException.class,
                () -> service.verifyNotify(body, ts, "nonceA", sig, "DEADBEEF0000"));
        assertTrue(unknown.getMessage().contains("序列号不匹配"), unknown.getMessage());

        BusinessException missing = assertThrows(BusinessException.class,
                () -> service.verifyNotify(body, ts, "nonceA", null, platformSerial));
        assertTrue(missing.getMessage().contains("签名头"), missing.getMessage());
    }

    @Test
    void refundsQueriesAndClosesOrder() {
        WeChatPayService service = service(platformCertPath);
        String status = service.refund("P2026121600001", "R2026121600001", new BigDecimal("10.00"), new BigDecimal("10.00"), "用户申请整单退款");
        assertEquals("PROCESSING", status);
        assertEquals("/v3/refund/domestic/refunds", lastPathAndQuery.get());
        JsonNode refundReq = read(lastBody.get());
        assertEquals("P2026121600001", refundReq.path("out_trade_no").asText());
        assertEquals("R2026121600001", refundReq.path("out_refund_no").asText());
        assertEquals(REFUND_NOTIFY_URL, refundReq.path("notify_url").asText());
        assertEquals(1000, refundReq.path("amount").path("refund").asInt());
        assertEquals(1000, refundReq.path("amount").path("total").asInt());

        assertEquals("SUCCESS", service.queryTradeState("P2026121600001").state());
        assertEquals("/v3/pay/transactions/out-trade-no/P2026121600001?mchid=" + MCHID, lastPathAndQuery.get());

        assertDoesNotThrow(() -> service.close("P2026121600001"));
        assertEquals("/v3/pay/transactions/out-trade-no/P2026121600001/close", lastPathAndQuery.get());
        assertEquals(MCHID, read(lastBody.get()).path("mchid").asText());
        assertTrue(authValid);
    }

    @Test
    void downloadsAndDecryptsPlatformCertificateWhenNotConfigured() {
        WeChatPayService service = service("");
        WxPayService.Prepay pre = service.prepay("P2026121600002", new BigDecimal("19.99"), "openid-test-2", "测试订单");
        assertEquals("wx2026prepay0001", pre.prepayId());
        // 首次调用应答无本地证书，会先下载 /v3/certificates（AES-GCM 解密证书）再完成应答验签。
        assertTrue(authValid);
    }

    @Test
    void rejectsResponseWithInvalidSignature() {
        signWithWrongKey = true;
        WeChatPayService service = service(platformCertPath);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.prepay("P2026121600003", new BigDecimal("1.00"), "openid-test-3", "测试订单"));
        assertEquals(ErrorCode.WECHAT, ex.code());
        assertTrue(ex.getMessage().contains("应答签名校验失败"), ex.getMessage());
    }

    @Test
    void constructorValidatesConfiguration() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new WeChatPayService(new WeChatPayService.Config("", APPID, "short", MERCHANT_SERIAL, "",
                        "", "http://insecure/notify", "", baseUrl)));
        String msg = ex.getMessage();
        assertTrue(msg.contains("WXPAY_MCHID"), msg);
        assertTrue(msg.contains("WXPAY_API_V3_KEY"), msg);
        assertTrue(msg.contains("WXPAY_PRIVATE_KEY_PATH"), msg);
        assertTrue(msg.contains("WXPAY_NOTIFY_URL"), msg);
    }

    // ---------- 本地模拟微信 APIv3 服务 ----------

    private static String successfulTrade() {
        return """
                {"appid":"%s","mchid":"%s","out_trade_no":"P2026121600001","transaction_id":"4200002026",
                 "trade_state":"SUCCESS","amount":{"total":1000,"currency":"CNY"}}
                """.formatted(APPID, MCHID);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getRawPath();
        String query = exchange.getRequestURI().getRawQuery();
        String pathAndQuery = path + (query == null ? "" : "?" + query);
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastPathAndQuery.set(pathAndQuery);
        lastBody.set(body);
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        lastAuthHeader.set(auth);
        authValid = verifyAuthorization(method, pathAndQuery, body, auth);
        if (!authValid) {
            respond(exchange, 401, "{\"code\":\"SIGN_ERROR\",\"message\":\"签名错误\"}", true);
            return;
        }
        if ("GET".equals(method) && "/v3/certificates".equals(path)) {
            String certPem = Files.readString(Path.of(platformCertPath));
            String cipher = encryptGcm(API_V3_KEY, "certificate", CERT_NONCE, certPem);
            String json = "{\"data\":[{\"serial_no\":\"" + platformSerial + "\",\"effective_time\":\"2026-01-01T00:00:00+08:00\","
                    + "\"expire_time\":\"2036-01-01T00:00:00+08:00\",\"encrypt_certificate\":{\"algorithm\":\"AEAD_AES_256_GCM\","
                    + "\"nonce\":\"" + CERT_NONCE + "\",\"associated_data\":\"certificate\",\"ciphertext\":\"" + cipher + "\"}}]}";
            respond(exchange, 200, json, false);
            return;
        }
        if ("POST".equals(method) && "/v3/pay/transactions/jsapi".equals(path)) {
            respond(exchange, 200, "{\"prepay_id\":\"wx2026prepay0001\"}", true);
            return;
        }
        if ("GET".equals(method) && path.equals("/v3/refund/domestic/refunds/R1")) {
            respond(exchange, 200, "{\"out_refund_no\":\"R1\",\"status\":\"PROCESSING\"}", true);
            return;
        }
        if ("GET".equals(method) && path.endsWith("/unsigned")) {
            respond(exchange, 200, successfulTrade().replace("P2026121600001", "unsigned"), false);
            return;
        }
        if ("GET".equals(method) && path.startsWith("/v3/pay/transactions/out-trade-no/")) {
            respond(exchange, 200, successfulTrade(), true);
            return;
        }
        if ("POST".equals(method) && path.equals("/v3/pay/transactions/out-trade-no/P2026121600001/close")) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        if ("POST".equals(method) && "/v3/refund/domestic/refunds".equals(path)) {
            JsonNode req = read(body);
            String refundNo = req.path("out_refund_no").asText();
            respond(exchange, 200, "{\"refund_id\":\"5000000038201905270979\",\"out_refund_no\":\"" + refundNo + "\",\"status\":\"PROCESSING\"}", true);
            return;
        }
        respond(exchange, 404, "{\"code\":\"RESOURCE_NOT_EXISTS\",\"message\":\"not found\"}", true);
    }

    private boolean verifyAuthorization(String method, String pathAndQuery, String body, String auth) {
        if (auth == null || !auth.startsWith("WECHATPAY2-SHA256-RSA2048 ")) return false;
        Map<String, String> fields = new LinkedHashMap<>();
        Matcher m = Pattern.compile("(\\w+)=\"([^\"]*)\"").matcher(auth);
        while (m.find()) fields.put(m.group(1), m.group(2));
        if (!MCHID.equals(fields.get("mchid")) || !MERCHANT_SERIAL.equals(fields.get("serial_no"))) return false;
        String message = method + "\n" + pathAndQuery + "\n" + fields.get("timestamp") + "\n" + fields.get("nonce_str")
                + "\n" + body + "\n";
        return WxPayCrypto.verify(message, fields.get("signature"), merchantPublicKey);
    }

    private void respond(HttpExchange exchange, int status, String json, boolean signed) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        if (signed) {
            String ts = now();
            String nonce = "stubnonce" + System.nanoTime();
            String sig = WxPayCrypto.sign(ts + "\n" + nonce + "\n" + json + "\n", signWithWrongKey ? merchantKey : platformKey);
            exchange.getResponseHeaders().add("Wechatpay-Timestamp", ts);
            exchange.getResponseHeaders().add("Wechatpay-Nonce", nonce);
            exchange.getResponseHeaders().add("Wechatpay-Signature", sig);
            exchange.getResponseHeaders().add("Wechatpay-Serial", platformSerial);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    // ---------- 工具 ----------

    private WeChatPayService service(String certPath) {
        return new WeChatPayService(new WeChatPayService.Config(MCHID, APPID, API_V3_KEY, MERCHANT_SERIAL,
                merchantKeyPath, certPath, NOTIFY_URL, REFUND_NOTIFY_URL, baseUrl));
    }

    private static String now() {
        return String.valueOf(Instant.now().getEpochSecond());
    }

    private String signNotify(String ts, String nonce, String body) {
        return WxPayCrypto.sign(ts + "\n" + nonce + "\n" + body + "\n", platformKey);
    }

    private String notifyBody(String eventType, String aad, String resourceJson) {
        String nonce = CERT_NONCE;
        String cipher = encryptGcm(API_V3_KEY, aad, nonce, resourceJson);
        return "{\"id\":\"EV-2026121600001\",\"create_time\":\"2026-12-16T18:00:00+08:00\",\"resource_type\":\"encrypt-resource\","
                + "\"event_type\":\"" + eventType + "\",\"summary\":\"回调\",\"resource\":{\"original_type\":\"" + aad + "\","
                + "\"algorithm\":\"AEAD_AES_256_GCM\",\"ciphertext\":\"" + cipher + "\",\"associated_data\":\"" + aad + "\","
                + "\"nonce\":\"" + nonce + "\"}}";
    }

    private static String encryptGcm(String key, String aad, String nonce, String plain) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "AES"),
                    new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode read(String json) {
        try {
            return cn.shiguang.common.Json.mapper.readTree(json);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
