package cn.shiguang.ai;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** ISBN 校验、ISBN-10/13 互转、文本/条码提取与近似匹配。 */
class IsbnUtilsTest {
    @Test
    void validatesCheckDigit() {
        assertTrue(IsbnUtils.validIsbn13("9787000000100"));
        assertFalse(IsbnUtils.validIsbn13("9787000000101"));
        assertTrue(IsbnUtils.validIsbn10("7000000104"));
        assertFalse(IsbnUtils.validIsbn10("7000000105"));
        assertTrue(IsbnUtils.validIsbn10("700000018X"));
    }

    @Test
    void convertsIsbn10To13() {
        assertEquals("9787000000100", IsbnUtils.toIsbn13("7000000104"));
        assertEquals("9787000000100", IsbnUtils.toIsbn13("7-0000-0010-4"));
        assertEquals("9787000000124", IsbnUtils.toIsbn13("7-0000-0012-0"));
        assertNull(IsbnUtils.toIsbn13("7-0000-0010-5"));
    }

    @Test
    void extractsFromBarcodesAndTexts() {
        assertEquals(List.of("9787000000100"), IsbnUtils.extractFromBarcodes(List.of("9787000000100", "bad")));
        var fromText = IsbnUtils.extractFromTexts(List.of("【mock】ISBN 7-0000-0012-0 灯下漫笔", "978-7-0000-0010-0"));
        // 13 位候选先提取，再处理 10 位并转为 13 位。
        assertEquals(List.of("9787000000100", "9787000000124"), fromText);
        assertTrue(IsbnUtils.extractFromTexts(List.of("无有效书号")).isEmpty());
    }

    @Test
    void detectsNearMatch() {
        assertTrue(IsbnUtils.nearMatch("9787000000100", "9787000000101"));
        assertFalse(IsbnUtils.nearMatch("9787000000100", "9787000000100"));
        assertFalse(IsbnUtils.nearMatch("9787000000100", "9787000000124"));
    }

    @Test
    void draftPriceAndTextNormalization() {
        assertEquals("39.80", PipelineSupport.draftSalePrice(null).toPlainString());
        assertEquals("14.00", PipelineSupport.draftSalePrice(new java.math.BigDecimal("40.00")).toPlainString());
        assertEquals("1.00", PipelineSupport.draftSalePrice(new java.math.BigDecimal("1.00")).toPlainString());
        assertEquals("ABC 山谷 来信", PipelineSupport.normalizeText("  ＡＢＣ　山谷   来信 "));
    }
}
