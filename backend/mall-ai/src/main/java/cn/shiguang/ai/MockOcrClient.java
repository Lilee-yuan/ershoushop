package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Mock OCR（默认）：按图片 URL 查 ai_mock_ocr_rule 返回可配置的条码与文本块；
 * 未配置规则时返回默认示例条码。规则 fail_times>0 时本次调用模拟失败并递减，
 * 用于验证管线失败重试与终态。所有调用（含失败）写入 ai_call_log，场景 GOODS_OCR。
 */
@Component
@ConditionalOnProperty(name = "ai.ocr.mock", havingValue = "true", matchIfMissing = true)
class MockOcrClient implements OcrClient {
    private static final String DEFAULT_BARCODE = "9787000000001";

    private final JdbcTemplate db;
    private final AiCallLogger logger;

    MockOcrClient(JdbcTemplate db, AiCallLogger logger) {
        this.db = db;
        this.logger = logger;
    }

    @Override
    public OcrResult barcodeAndText(String imageUrl) {
        long start = System.nanoTime();
        if (imageUrl == null || imageUrl.isBlank()) {
            logger.log(new AiCallLogger.Entry("GOODS_OCR", "mock-ocr", "mock-ocr", null, null,
                    BigDecimal.ZERO, "CNY", 1, false, "图片地址为空", true));
            throw new OcrException("图片地址为空");
        }
        var rules = db.queryForList(
            "SELECT id,barcodes,texts,fail_times FROM ai_mock_ocr_rule WHERE image_url=?", imageUrl);
        if (!rules.isEmpty()) {
            var r = rules.get(0);
            int failTimes = ((Number) r.get("fail_times")).intValue();
            if (failTimes > 0) {
                int n = db.update("UPDATE ai_mock_ocr_rule SET fail_times=fail_times-1 WHERE id=? AND fail_times>0",
                        r.get("id"));
                if (n == 1) {
                    logger.log(new AiCallLogger.Entry("GOODS_OCR", "mock-ocr", "mock-ocr", null, null,
                            BigDecimal.ZERO, "CNY", duration(start), false, "mock OCR 模拟失败", true));
                    throw new OcrException("mock OCR 模拟失败");
                }
            }
            List<String> barcodes = list(r.get("barcodes"));
            List<String> texts = list(r.get("texts"));
            logger.log(new AiCallLogger.Entry("GOODS_OCR", "mock-ocr", "mock-ocr", null, null,
                    BigDecimal.ZERO, "CNY", duration(start), true, null, true));
            return new OcrResult(barcodes, texts);
        }
        logger.log(new AiCallLogger.Entry("GOODS_OCR", "mock-ocr", "mock-ocr", null, null,
                BigDecimal.ZERO, "CNY", duration(start), true, null, true));
        return new OcrResult(List.of(DEFAULT_BARCODE), List.of("【mock】默认识别文本"));
    }

    private List<String> list(Object raw) {
        if (raw == null) return List.of();
        try {
            List<String> l = Json.mapper.readValue(String.valueOf(raw),
                    Json.mapper.getTypeFactory().constructCollectionType(List.class, String.class));
            return l == null ? List.of() : l;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INTERNAL, "mock OCR 规则格式错误");
        }
    }

    private int duration(long start) {
        return (int) Math.max(1, (System.nanoTime() - start) / 1_000_000);
    }
}
