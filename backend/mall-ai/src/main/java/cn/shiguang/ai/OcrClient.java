package cn.shiguang.ai;

import java.util.List;

/**
 * OCR / 图像识别适配层：只暴露条码与文本块，业务步骤不感知具体供应商。
 * 默认 MockOcrClient（ai.ocr.mock=true）；接入真实云 OCR 时设置 ai.ocr.mock=false。
 */
public interface OcrClient {
    record OcrResult(List<String> barcodes, List<String> textBlocks) {}

    OcrResult barcodeAndText(String imageUrl);
}
