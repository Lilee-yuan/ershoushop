package cn.shiguang.trade;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Json;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;

/**
 * 微信支付 APIv3 真实实现（wxpay.mock=false）。
 *
 * 覆盖能力：
 *  - JSAPI 下单（/v3/pay/transactions/jsapi）与小程序 wx.requestPayment 调起参数签名；
 *  - 请求认证：商户 API 证书私钥 SHA256-RSA 签名（Authorization: WECHATPAY2-SHA256-RSA2048 ...）；
 *  - 应答验签与回调验签：按 Wechatpay-Serial 匹配平台证书，时间戳 ±5 分钟防重放；
 *  - 回调资源 AES-256-GCM 解密（APIv3 密钥）；
 *  - 平台证书自动下载（/v3/certificates）、缓存、按未知序列号触发轮换刷新；
 *  - 查单、关单、退款申请（/v3/refund/domestic/refunds）。
 *
 * 任何签名/解密/配置错误一律抛出 WECHAT 业务异常，绝不降级为模拟支付。
 */
@Service
@ConditionalOnProperty(name = "wxpay.mock", havingValue = "false")
class WeChatPayService implements WxPayService {
    private static final Logger log = LoggerFactory.getLogger(WeChatPayService.class);
    private static final int MAX_CLOCK_SKEW_SECONDS = 300;
    private static final long CERT_REFRESH_INTERVAL_MS = 12 * 3600_000L;
    private static final long CERT_RETRY_EMPTY_MS = 10_000L;
    private static final long CERT_RETRY_UNKNOWN_MS = 60_000L;

    /** 商户配置（apiBase 可指向本地桩服务，用于单测/联调）。 */
    record Config(String mchid, String appid, String apiV3Key, String serialNo, String privateKeyPath,
                  String platformCertPath, String notifyUrl, String refundNotifyUrl, String apiBase) {}

    private final Config cfg;
    private final PrivateKey merchantKey;
    private final RestClient client;
    private final Map<String, X509Certificate> platformCerts = new ConcurrentHashMap<>();
    private volatile long lastCertRefresh = 0L;
    private volatile long lastCertAttempt = 0L;

    @Autowired
    WeChatPayService(@Value("${wxpay.mchid:}") String mchid,
                     @Value("${wxpay.appid:}") String appid,
                     @Value("${wxpay.api-v3-key:}") String apiV3Key,
                     @Value("${wxpay.serial-no:}") String serialNo,
                     @Value("${wxpay.private-key-path:}") String privateKeyPath,
                     @Value("${wxpay.platform-cert-path:}") String platformCertPath,
                     @Value("${wxpay.notify-url:}") String notifyUrl,
                     @Value("${wxpay.refund-notify-url:}") String refundNotifyUrl,
                     @Value("${wxpay.api-base:https://api.mch.weixin.qq.com}") String apiBase) {
        this(new Config(mchid, appid, apiV3Key, serialNo, privateKeyPath, platformCertPath, notifyUrl, refundNotifyUrl, apiBase));
    }

    WeChatPayService(Config cfg) {
        List<String> problems = new ArrayList<>();
        if (blank(cfg.mchid())) problems.add("WXPAY_MCHID");
        if (blank(cfg.appid())) problems.add("WXPAY_APPID");
        if (blank(cfg.serialNo())) problems.add("WXPAY_SERIAL_NO");
        if (cfg.apiV3Key() == null || cfg.apiV3Key().getBytes(StandardCharsets.UTF_8).length != 32)
            problems.add("WXPAY_API_V3_KEY(必须为 32 字节)");
        if (blank(cfg.privateKeyPath())) problems.add("WXPAY_PRIVATE_KEY_PATH");
        if (blank(cfg.notifyUrl()) || !cfg.notifyUrl().startsWith("https://"))
            problems.add("WXPAY_NOTIFY_URL(必须为 https 公网地址)");
        if (blank(cfg.refundNotifyUrl()) || !cfg.refundNotifyUrl().startsWith("https://"))
            problems.add("WXPAY_REFUND_NOTIFY_URL(必须为 https 公网地址)");
        if (blank(cfg.apiBase())) problems.add("WXPAY_API_BASE");
        if (!problems.isEmpty()) {
            throw new IllegalStateException("生产模式 wxpay.mock=false 配置不完整或不符合要求：" + String.join(" / ", problems));
        }
        this.cfg = new Config(cfg.mchid(), cfg.appid(), cfg.apiV3Key(), cfg.serialNo(), cfg.privateKeyPath(),
                cfg.platformCertPath() == null ? "" : cfg.platformCertPath(),
                cfg.notifyUrl(), cfg.refundNotifyUrl(),
                cfg.apiBase().endsWith("/") ? cfg.apiBase().substring(0, cfg.apiBase().length() - 1) : cfg.apiBase());
        this.merchantKey = WxPayCrypto.loadPrivateKey(readFile(cfg.privateKeyPath(), "商户 API 私钥"));
        if (!blank(cfg.platformCertPath())) {
            try {
                for (X509Certificate cert : WxPayCrypto.loadCertificates(readFile(cfg.platformCertPath(), "微信支付平台证书"))) {
                    platformCerts.put(WxPayCrypto.serialOf(cert), cert);
                }
                log.info("已从本地加载微信支付平台证书 {} 张", platformCerts.size());
            } catch (RuntimeException e) {
                throw new IllegalStateException("微信支付平台证书加载失败：" + e.getMessage(), e);
            }
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(10000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public boolean isMock() {
        return false;
    }

    // ---------- 预支付 / 调起支付 ----------

    @Override
    public Prepay prepay(String payNo, BigDecimal amount, String openid, String description) {
        if (blank(openid)) throw new BusinessException(ErrorCode.WECHAT, "缺少会员微信 openid，无法发起微信支付");
        Map<String, Object> amountNode = new LinkedHashMap<>();
        amountNode.put("total", toCents(amount));
        amountNode.put("currency", "CNY");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", cfg.appid());
        body.put("mchid", cfg.mchid());
        body.put("description", abbreviate(blank(description) ? "拾光集订单" : description, 127));
        body.put("out_trade_no", payNo);
        body.put("notify_url", cfg.notifyUrl());
        body.put("amount", amountNode);
        body.put("payer", Map.of("openid", openid));
        JsonNode res = execute("POST", "/v3/pay/transactions/jsapi", body, true);
        String prepayId = res.path("prepay_id").asText("");
        if (prepayId.isBlank()) throw new BusinessException(ErrorCode.WECHAT, "微信支付下单未返回 prepay_id");
        return new Prepay(prepayId, jsapiParams(prepayId));
    }

    @Override
    public Map<String, Object> repayParams(String prepayId) {
        if (blank(prepayId)) throw new BusinessException(ErrorCode.WECHAT, "预支付单号缺失，无法生成调起支付参数");
        return jsapiParams(prepayId);
    }

    private Map<String, Object> jsapiParams(String prepayId) {
        String timeStamp = String.valueOf(Instant.now().getEpochSecond());
        String nonceStr = WxPayCrypto.nonce(32);
        String pkg = "prepay_id=" + prepayId;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("appId", cfg.appid());
        params.put("timeStamp", timeStamp);
        params.put("nonceStr", nonceStr);
        params.put("package", pkg);
        params.put("signType", "RSA");
        params.put("paySign", WxPayCrypto.paySign(cfg.appid(), timeStamp, nonceStr, pkg, merchantKey));
        return params;
    }

    // ---------- 回调验签与解密 ----------

    @Override
    public ChannelResult verifyNotify(String body, String timestamp, String nonce, String signature, String serial) {
        if (blank(body) || blank(timestamp) || blank(nonce) || blank(signature) || blank(serial)) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调缺少报文或签名头");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调时间戳非法");
        }
        if (Math.abs(Instant.now().getEpochSecond() - ts) > MAX_CLOCK_SKEW_SECONDS) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调时间戳超出允许范围");
        }
        X509Certificate cert = certificateFor(serial);
        String message = timestamp.trim() + "\n" + nonce + "\n" + body + "\n";
        if (!WxPayCrypto.verify(message, signature, cert.getPublicKey())) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调签名校验失败");
        }
        JsonNode root;
        try {
            root = Json.mapper.readTree(body);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调报文格式错误");
        }
        String eventType = root.path("event_type").asText("");
        JsonNode resource = root.path("resource");
        if (resource.isMissingNode() || resource.path("ciphertext").asText("").isBlank()) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调缺少加密资源");
        }
        String plain = WxPayCrypto.decryptGcm(cfg.apiV3Key(), resource.path("associated_data").asText(""),
                resource.path("nonce").asText(""), resource.path("ciphertext").asText());
        JsonNode data;
        try {
            data = Json.mapper.readTree(plain);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调资源格式错误");
        }
        if (eventType.startsWith("REFUND.")) {
            String refundStatus = data.path("refund_status").asText("");
            if (!cfg.mchid().equals(data.path("mchid").asText())) {
                throw new BusinessException(ErrorCode.WECHAT, "退款通知商户号不匹配");
            }
            return new ChannelResult(eventType, data.path("out_trade_no").asText(null),
                    data.path("transaction_id").asText(null), refundStatus, data.path("out_refund_no").asText(null), null);
        }
        if (!"TRANSACTION.SUCCESS".equals(eventType) || !"SUCCESS".equals(data.path("trade_state").asText())) {
            throw new BusinessException(ErrorCode.WECHAT, "支付通知事件或状态不匹配");
        }
        return tradeResult(eventType, data);
    }

    private ChannelResult tradeResult(String event, JsonNode data) {
        String payNo = data.path("out_trade_no").asText("");
        if (payNo.isBlank() || !cfg.mchid().equals(data.path("mchid").asText())
                || !cfg.appid().equals(data.path("appid").asText())) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付商户、应用或订单信息不匹配");
        }
        String state = data.path("trade_state").asText("");
        String txn = data.path("transaction_id").asText("");
        JsonNode amount = data.path("amount");
        JsonNode total = amount.path("total");
        if ("SUCCESS".equals(state) && (txn.isBlank() || !total.isIntegralNumber() || !total.canConvertToLong()
                || total.longValue() <= 0 || !"CNY".equals(amount.path("currency").asText()))) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付交易号或金额异常");
        }
        return new ChannelResult(event, payNo, txn, state, null, total.isIntegralNumber() ? total.longValue() : null);
    }

    // ---------- 退款 / 查单 / 关单 ----------

    @Override
    public String refund(String payNo, String refundNo, BigDecimal refundAmount, BigDecimal totalAmount, String reason) {
        Map<String, Object> amountNode = new LinkedHashMap<>();
        amountNode.put("refund", toCents(refundAmount));
        amountNode.put("total", toCents(totalAmount));
        amountNode.put("currency", "CNY");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("out_trade_no", payNo);
        body.put("out_refund_no", refundNo);
        if (!blank(reason)) body.put("reason", abbreviate(reason, 80));
        body.put("notify_url", cfg.refundNotifyUrl());
        body.put("amount", amountNode);
        JsonNode res = execute("POST", "/v3/refund/domestic/refunds", body, true);
        if (!refundNo.equals(res.path("out_refund_no").asText())) {
            throw new BusinessException(ErrorCode.WECHAT, "微信退款应答单号不匹配");
        }
        String status = res.path("status").asText("");
        if ("SUCCESS".equals(status) || "PROCESSING".equals(status)) return status;
        throw new BusinessException(ErrorCode.WECHAT, "微信退款申请未受理（状态 " + (status.isBlank() ? "未知" : status) + "）");
    }

    @Override
    public String queryRefund(String refundNo) {
        JsonNode res = execute("GET", "/v3/refund/domestic/refunds/" + refundNo, null, true);
        if (res.isMissingNode()) return "NOT_FOUND";
        if (!refundNo.equals(res.path("out_refund_no").asText())) {
            throw new BusinessException(ErrorCode.WECHAT, "微信退款查询返回的退款单号不匹配");
        }
        return res.path("status").asText(null);
    }

    @Override
    public ChannelResult queryTradeState(String payNo) {
        JsonNode res = execute("GET", "/v3/pay/transactions/out-trade-no/" + payNo + "?mchid=" + cfg.mchid(), null, true);
        ChannelResult result = tradeResult("QUERY", res);
        if (!payNo.equals(result.payNo())) throw new BusinessException(ErrorCode.WECHAT, "微信查单返回的订单号不匹配");
        return result;
    }

    @Override
    public void close(String payNo) {
        execute("POST", "/v3/pay/transactions/out-trade-no/" + payNo + "/close", Map.of("mchid", cfg.mchid()), true);
    }

    // ---------- 平台证书 ----------

    private synchronized X509Certificate certificateFor(String serial) {
        String key = serial.trim().toUpperCase(Locale.ROOT);
        X509Certificate cert = platformCerts.get(key);
        if (cert != null && cert.getNotAfter().toInstant().isAfter(Instant.now())) return cert;
        refreshCertificates(false);
        cert = platformCerts.get(key);
        if (cert == null) throw new BusinessException(ErrorCode.WECHAT, "微信支付平台证书序列号不匹配：" + key);
        return cert;
    }

    /** 下载并缓存微信支付平台证书；对未知序列号限频强制刷新以支持证书轮换。 */
    private synchronized void refreshCertificates(boolean force) {
        long now = System.currentTimeMillis();
        boolean fresh = !platformCerts.isEmpty() && now - lastCertRefresh < CERT_REFRESH_INTERVAL_MS;
        if (!force && fresh) return;
        long minInterval = platformCerts.isEmpty() ? CERT_RETRY_EMPTY_MS : CERT_RETRY_UNKNOWN_MS;
        if (!force && lastCertAttempt != 0 && now - lastCertAttempt < minInterval) return;
        if (force && lastCertAttempt != 0 && now - lastCertAttempt < minInterval) return;
        lastCertAttempt = now;
        try {
            JsonNode res = execute("GET", "/v3/certificates", null, false);
            int loaded = 0;
            for (JsonNode item : res.path("data")) {
                String serial = item.path("serial_no").asText("");
                JsonNode enc = item.path("encrypt_certificate");
                if (serial.isBlank() || enc.isMissingNode()) continue;
                String pem = WxPayCrypto.decryptGcm(cfg.apiV3Key(), enc.path("associated_data").asText(""),
                        enc.path("nonce").asText(""), enc.path("ciphertext").asText(""));
                for (X509Certificate cert : WxPayCrypto.loadCertificates(pem)) {
                    platformCerts.put(WxPayCrypto.serialOf(cert), cert);
                    platformCerts.put(serial.trim().toUpperCase(Locale.ROOT), cert);
                    loaded++;
                }
            }
            lastCertRefresh = System.currentTimeMillis();
            log.info("微信支付平台证书已刷新：本次加载 {} 张，缓存 {} 个序列号", loaded, platformCerts.size());
        } catch (RuntimeException e) {
            log.warn("微信支付平台证书下载失败：{}", e.getMessage());
            if (platformCerts.isEmpty()) {
                throw e instanceof BusinessException be ? be : new BusinessException(ErrorCode.WECHAT, "微信支付平台证书不可用");
            }
        }
    }

    // ---------- HTTP 调用与应答验签 ----------

    private JsonNode execute(String method, String pathAndQuery, Map<String, Object> body, boolean verifyResponse) {
        String bodyText = body == null ? "" : Json.write(body);
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = WxPayCrypto.nonce(32);
        String authorization = WxPayCrypto.authorizationHeader(cfg.mchid(), cfg.serialNo(), method, pathAndQuery,
                bodyText, merchantKey, timestamp, nonce);
        try {
            RestClient.RequestBodySpec spec = client.method(HttpMethod.valueOf(method))
                    .uri(cfg.apiBase() + pathAndQuery)
                    .header("Authorization", authorization)
                    .header("Accept", "application/json");
            if (!bodyText.isEmpty()) spec.contentType(MediaType.APPLICATION_JSON).body(bodyText);
            ResponseEntity<String> resp = spec.retrieve().toEntity(String.class);
            String respText = resp.getBody() == null ? "" : resp.getBody();
            if (pathAndQuery.endsWith("/close")) {
                if (resp.getStatusCode().value() != 204) throw new BusinessException(ErrorCode.WECHAT, "微信关单结果不明确");
            } else if (verifyResponse) {
                verifyResponseSignature(resp.getHeaders(), respText);
            }
            return respText.isBlank() ? Json.mapper.createObjectNode() : Json.mapper.readTree(respText);
        } catch (HttpStatusCodeException e) {
            String code = "";
            try {
                code = Json.mapper.readTree(e.getResponseBodyAsString()).path("code").asText("");
            } catch (Exception ignored) {
            }
            if ("GET".equals(method) && pathAndQuery.startsWith("/v3/refund/domestic/refunds/")
                    && e.getStatusCode().value() == 404 && "RESOURCE_NOT_EXISTS".equals(code)) {
                return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
            }
            log.warn("微信支付接口 {} {} 失败 status={} code={} body={}", method, pathAndQuery,
                    e.getStatusCode().value(), code, abbreviate(e.getResponseBodyAsString(), 300));
            throw new BusinessException(ErrorCode.WECHAT, "微信支付接口调用失败（HTTP " + e.getStatusCode().value()
                    + (code.isBlank() ? "" : " " + code) + "）");
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.warn("微信支付接口 {} {} 调用异常：{}", method, pathAndQuery, e.getMessage());
            throw new BusinessException(ErrorCode.WECHAT, "微信支付服务暂时不可用");
        }
    }

    /** 查单等有应答正文的接口必须验签。 */
    private void verifyResponseSignature(HttpHeaders headers, String body) {
        String signature = headers.getFirst("Wechatpay-Signature");
        String timestamp = headers.getFirst("Wechatpay-Timestamp");
        String nonce = headers.getFirst("Wechatpay-Nonce");
        String serial = headers.getFirst("Wechatpay-Serial");
        if (blank(signature) || blank(timestamp) || blank(nonce) || blank(serial)) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付应答缺少签名头");
        }
        if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp.trim())) > MAX_CLOCK_SKEW_SECONDS) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付应答时间戳超出允许范围");
        }
        X509Certificate cert = certificateFor(serial);
        String message = timestamp.trim() + "\n" + nonce + "\n" + body + "\n";
        if (!WxPayCrypto.verify(message, signature, cert.getPublicKey())) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付应答签名校验失败");
        }
    }

    // ---------- 工具 ----------

    private static String readFile(String path, String label) {
        try {
            return Files.readString(Path.of(path), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(label + "读取失败：" + path + "（" + e.getMessage() + "）");
        }
    }

    private static long toCents(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) throw new BusinessException(ErrorCode.INVALID, "支付金额非法");
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
