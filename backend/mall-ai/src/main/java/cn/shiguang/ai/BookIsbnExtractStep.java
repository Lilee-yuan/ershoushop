package cn.shiguang.ai;

import java.util.*;
import org.springframework.stereotype.Component;

/**
 * 图书管线步骤 1 · ISBN 提取。
 * 优先使用 OCR 条码；无条码则从 OCR 文本块正则提取 ISBN-10/13 并校验校验位。
 * 识别不到 → REVIEW（人工补录 ISBN）；多个候选 → REVIEW（近似/歧义匹配人工确认）。
 */
@Component
class BookIsbnExtractStep implements PipelineStep {
    @Override public String taskType() { return PipelineTypes.BOOK; }
    @Override public int order() { return 0; }
    @Override public String name() { return "ISBN_EXTRACT"; }

    @Override
    public void execute(PipelineContext ctx) {
        // 人工修正优先：REVIEW 后提交的 isbn 直接采用。
        String corrected = ctx.corrected("isbn");
        if (corrected != null) {
            String isbn13 = IsbnUtils.toIsbn13(corrected);
            if (isbn13 == null) {
                throw new ReviewException("INVALID_ISBN", "人工补录的 ISBN 校验位不合法：" + corrected, Map.of());
            }
            ctx.putState("isbn", isbn13);
            ctx.putState("isbnSource", "MANUAL");
            ctx.putState("isbnCandidates", List.of(isbn13));
            return;
        }

        List<String> imageUrls = ctx.imageUrls();
        if (imageUrls.isEmpty()) throw new IllegalStateException("imageUrls 不能为空");

        List<String> barcodes = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (String url : imageUrls) {
            OcrClient.OcrResult r = ctx.recognize(url);
            if (r != null) {
                if (r.barcodes() != null) barcodes.addAll(r.barcodes());
                if (r.textBlocks() != null) texts.addAll(r.textBlocks());
            }
        }
        ctx.putState("ocrBarcodes", barcodes);
        ctx.putState("ocrTexts", texts);

        List<String> fromBarcode = IsbnUtils.extractFromBarcodes(barcodes);
        List<String> fromText = IsbnUtils.extractFromTexts(texts);
        LinkedHashSet<String> all = new LinkedHashSet<>(fromBarcode);
        all.addAll(fromText);

        if (all.isEmpty()) {
            throw new ReviewException("ISBN_NOT_FOUND", "未识别到合法 ISBN，请人工补录",
                    Map.of("textBlocks", texts, "imageUrls", imageUrls));
        }
        if (all.size() > 1) {
            throw new ReviewException("NEAR_MATCH", "识别到多个候选 ISBN，请人工确认",
                    Map.of("candidates", new ArrayList<>(all), "textBlocks", texts));
        }
        String isbn = all.iterator().next();
        ctx.putState("isbn", isbn);
        ctx.putState("isbnSource", fromBarcode.isEmpty() ? "TEXT" : "BARCODE");
        ctx.putState("isbnCandidates", new ArrayList<>(all));
    }
}
