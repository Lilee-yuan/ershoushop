package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 云 OCR 适配器骨架（腾讯云 / 阿里云通用 OCR + 条码）。
 * 凭证只从环境变量读取（默认 AI_OCR_SECRET_ID / AI_OCR_SECRET_KEY），不写死、不入库。
 * 真实签名请求：按供应商文档在 buildSignedRequest 中补全签名头后即可复用解析与日志逻辑。
 */
@Component
@ConditionalOnProperty(name = "ai.ocr.mock", havingValue = "false")
class CloudOcrClient implements OcrClient {
    private final Environment env;
    private final AiCallLogger logger;
    private final String endpoint;
    private final String secretIdRef;
    private final String secretKeyRef;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    CloudOcrClient(Environment env, AiCallLogger logger,
                   @Value("${ai.ocr.endpoint:https://ocr.tencentcloudapi.com}") String endpoint,
                   @Value("${ai.ocr.secret-id-ref:AI_OCR_SECRET_ID}") String secretIdRef,
                   @Value("${ai.ocr.secret-key-ref:AI_OCR_SECRET_KEY}") String secretKeyRef) {
        this.env = env;
        this.logger = logger;
        this.endpoint = endpoint;
        this.secretIdRef = secretIdRef;
        this.secretKeyRef = secretKeyRef;
    }

    @Override
    public OcrResult barcodeAndText(String imageUrl) {
        long start = System.nanoTime();
        String secretId = env.getProperty(secretIdRef);
        String secretKey = env.getProperty(secretKeyRef);
        if (secretId == null || secretId.isBlank() || secretKey == null || secretKey.isBlank()) {
            log(false, duration(start), "OCR 凭证未配置：" + secretIdRef + "/" + secretKeyRef);
            throw new BusinessException(ErrorCode.AI_FAILED, "OCR 凭证未配置");
        }
        try {
            HttpRequest req = buildSignedRequest(imageUrl, secretId, secretKey);
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) throw new OcrException("OCR 上游 HTTP " + resp.statusCode());
            JsonNode body = Json.mapper.readTree(resp.body());
            List<String> barcodes = new ArrayList<>();
            List<String> texts = new ArrayList<>();
            for (JsonNode item : body.path("Response").path("BarcodeDetections")) {
                if (item.has("Value")) barcodes.add(item.get("Value").asText());
            }
            for (JsonNode item : body.path("Response").path("TextDetections")) {
                if (item.has("DetectedText")) texts.add(item.get("DetectedText").asText());
            }
            if (!body.path("Response").path("Error").isMissingNode()) {
                String msg = body.path("Response").path("Error").path("Message").asText("OCR 供应商返回错误");
                throw new OcrException(msg);
            }
            log(true, duration(start), null);
            return new OcrResult(barcodes, texts);
        } catch (OcrException e) {
            log(false, duration(start), e.getMessage());
            throw e;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log(false, duration(start), "OCR 调用失败：" + e.getMessage());
            throw new OcrException("OCR 调用失败：" + e.getMessage());
        }
    }

    /**
     * 构造签名请求骨架：腾讯云 API 3.0 TC3-HMAC-SHA256 签名需按 Action/Region/时间戳计算 Authorization 头。
     * 接入时在此实现签名并返回 POST 请求；其余流程（解析、日志、异常归类）已就绪。
     */
    private HttpRequest buildSignedRequest(String imageUrl, String secretId, String secretKey) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ImageUrl", imageUrl);
        payload.put("NeedBarcode", true);
        payload.put("NeedText", true);
        String body;
        try {
            body = Json.mapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INTERNAL);
        }
        // TODO 接入时替换为 TC3-HMAC-SHA256 签名头：Authorization / X-TC-Action / X-TC-Timestamp / X-TC-Version。
        return HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json")
                .header("X-TC-Action", "GeneralAccurateOCR")
                .header("X-Api-Key-Ref", secretIdRef)
                .header("X-Api-Secret-Configured", secretKey.isBlank() ? "0" : "1")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private void log(boolean ok, int durationMs, String error) {
        logger.log(new AiCallLogger.Entry("GOODS_OCR", "cloud-ocr", "cloud-ocr", null, null,
                BigDecimal.ZERO, "CNY", Math.max(1, durationMs), ok, error, false));
    }

    private int duration(long start) {
        return (int) Math.max(1, (System.nanoTime() - start) / 1_000_000);
    }
}
