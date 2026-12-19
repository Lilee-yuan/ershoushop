package cn.shiguang.trade;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 微信支付 APIv3 密码学工具（纯函数，便于单测）：
 * SHA256-RSA 签名/验签、APIv3 请求签名头、JSAPI 调起支付签名、AES-256-GCM 解密、PEM 私钥/证书解析。
 */
final class WxPayCrypto {
    private static final String NONCE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private WxPayCrypto() {}

    static String nonce(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) sb.append(NONCE_CHARS.charAt(RANDOM.nextInt(NONCE_CHARS.length())));
        return sb.toString();
    }

    static String sign(String message, PrivateKey key) {
        try {
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("微信支付签名失败", e);
        }
    }

    static boolean verify(String message, String signatureBase64, PublicKey key) {
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(signatureBase64));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 构造 APIv3 请求 Authorization 头（WECHATPAY2-SHA256-RSA2048）：
     * 签名串 = HTTP方法\nURL路径(含查询串)\n时间戳\n随机串\n请求体\n。
     */
    static String authorizationHeader(String mchid, String serialNo, String method, String urlPathAndQuery,
                                     String body, PrivateKey key, String timestamp, String nonce) {
        String message = method + "\n" + urlPathAndQuery + "\n" + timestamp + "\n" + nonce + "\n"
                + (body == null ? "" : body) + "\n";
        String signature = sign(message, key);
        return "WECHATPAY2-SHA256-RSA2048 mchid=\"" + mchid + "\",nonce_str=\"" + nonce + "\",signature=\"" + signature
                + "\",timestamp=\"" + timestamp + "\",serial_no=\"" + serialNo + "\"";
    }

    /** 小程序调起支付签名：appId\ntimeStamp\nnonceStr\npackage\n。 */
    static String paySign(String appId, String timeStamp, String nonceStr, String packageValue, PrivateKey key) {
        return sign(appId + "\n" + timeStamp + "\n" + nonceStr + "\n" + packageValue + "\n", key);
    }

    /** AES-256-GCM 解密（key 为 32 字节 APIv3 密钥；密文 Base64 解码后末尾 16 字节为认证标签）。 */
    static String decryptGcm(String apiV3Key, String associatedData, String nonce, String ciphertextBase64) {
        byte[] key = apiV3Key == null ? new byte[0] : apiV3Key.getBytes(StandardCharsets.UTF_8);
        if (key.length != 32) throw new BusinessException(ErrorCode.WECHAT, "微信支付 APIv3 密钥必须为 32 字节");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
            if (associatedData != null && !associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] plain = cipher.doFinal(Base64.getDecoder().decode(ciphertextBase64));
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.WECHAT, "微信支付回调数据解密失败");
        }
    }

    /** 解析 PKCS#8 PEM 私钥（微信商户平台 apiclient_key.pem）。 */
    static PrivateKey loadPrivateKey(String pem) {
        try {
            String cleaned = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s+", "");
            byte[] der = Base64.getDecoder().decode(cleaned);
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            throw new IllegalStateException("商户私钥解析失败：需为 PKCS#8 PEM（-----BEGIN PRIVATE KEY-----）", e);
        }
    }

    /** 解析 PEM 证书（一个文件可包含多张证书）。 */
    static List<X509Certificate> loadCertificates(String pem) {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            Collection<? extends Certificate> certs = factory.generateCertificates(
                    new ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8)));
            List<X509Certificate> out = new ArrayList<>();
            for (Certificate c : certs) out.add((X509Certificate) c);
            if (out.isEmpty()) throw new IllegalStateException("未找到证书");
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("平台证书解析失败：需为 PEM 格式 X.509 证书", e);
        }
    }

    /** 证书序列号规范化为大写十六进制（与微信请求/回调头 Wechatpay-Serial 对齐）。 */
    static String serialOf(X509Certificate cert) {
        return cert.getSerialNumber().toString(16).toUpperCase(Locale.ROOT);
    }
}
