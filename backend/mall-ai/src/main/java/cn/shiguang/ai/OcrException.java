package cn.shiguang.ai;

/** OCR 调用失败（供应商异常、超时或 mock 模拟失败），由管线按统一重试策略处理。 */
class OcrException extends RuntimeException {
    OcrException(String message) { super(message); }
}
