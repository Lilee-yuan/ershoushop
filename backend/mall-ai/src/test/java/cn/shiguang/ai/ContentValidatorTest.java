package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;

/** 阶段九内容校验：主张识别与核实、材质一致性、字数约束、内容摘要、模板灰度分桶。 */
class ContentValidatorTest {
    private final AttrDictionaryService dict = Mockito.mock(AttrDictionaryService.class);
    private final ContentValidator validator;

    ContentValidatorTest() {
        Mockito.when(dict.canonicalValues("material")).thenReturn(List.of("羊毛", "棉", "涤纶"));
        List<Map<String, Object>> syn = new ArrayList<>();
        syn.add(Map.of("attr_key", "material", "synonym", "纯棉", "canonical_value", "棉"));
        syn.add(Map.of("attr_key", "material", "synonym", "全棉", "canonical_value", "棉"));
        Mockito.when(dict.synonyms()).thenReturn(syn);
        Mockito.when(dict.normalize("material", "纯棉")).thenReturn("棉");
        Mockito.when(dict.normalize("material", "棉")).thenReturn("棉");
        Mockito.when(dict.normalize("material", "羊毛")).thenReturn("羊毛");
        Mockito.when(dict.normalize("material", "涤纶")).thenReturn("涤纶");
        validator = new ContentValidator(dict);
    }

    @Test
    void detectsGiftAwardNoteClaimsAsUnverified() {
        var claims = validator.unverifiedClaims("BOOK", "九成新｜山谷来信｜茅盾文学奖",
                "本书曾获茅盾文学奖，附赠精美书签，有作者亲笔签名，值得收藏。", null, "示例出版社；第2版");
        Set<String> types = new HashSet<>();
        for (var c : claims) types.add(c.get("type"));
        assertTrue(types.contains("GIFT"), "应识别附赠");
        assertTrue(types.contains("AWARD"), "应识别奖项");
        assertTrue(types.contains("NOTE"), "应识别签名/笔记");
        assertTrue(claims.stream().anyMatch(c -> "GIFT".equals(c.get("type")) && String.valueOf(c.get("text")).contains("精美书签")),
                "主张展示应带所在句上下文以便审核定位：" + claims);
    }

    @Test
    void verifiedAwardFromVerifiedTextPasses() {
        var claims = validator.unverifiedClaims("BOOK", "九成新｜山谷来信｜茅盾文学奖", "本书曾获茅盾文学奖。", null,
                "示例出版社；曾获茅盾文学奖");
        assertTrue(claims.isEmpty(), "已核实奖项不应被拦截：" + claims);
    }

    @Test
    void materialClaimMustMatchClothingMaterial() {
        var mismatch = validator.unverifiedClaims("CLOTHING", "优衣库 外套 深蓝 羊毛 M码",
                "材质采用羊毛，保暖舒适。", "棉", "");
        assertTrue(mismatch.stream().anyMatch(c -> "MATERIAL".equals(c.get("type"))), "材质不一致应未核实");

        var missing = validator.unverifiedClaims("CLOTHING", "外套", "材质为纯棉，穿着舒适。", null, "");
        assertTrue(missing.stream().anyMatch(c -> "MATERIAL".equals(c.get("type"))), "材质为空应未核实");

        var match = validator.unverifiedClaims("CLOTHING", "优衣库 外套 深蓝 棉 M码",
                "材质采用纯棉，穿着舒适。", "棉", "");
        assertTrue(match.stream().noneMatch(c -> "MATERIAL".equals(c.get("type"))), "同义词纯棉=棉应已核实");
    }

    @Test
    void placeholderNoteWordingIsNotTreatedAsClaim() {
        String desc = "《海边的旧书店》由林间著，拾光文艺出版社出版。本品为八成新二手图书。瑕疵披露：待补充，请以商品实物图为准。"
                + "笔记与附件情况：待补充（以实物核验为准）。说明：本描述仅依据已录入的商品事实整理，缺失信息以“待补充”标注，未核实的情况不作承诺。下单前请仔细查看商品实拍图与品相说明。";
        var claims = validator.unverifiedClaims("BOOK", "八成新｜海边的旧书店｜拾光文艺出版社", desc, null,
                "林间；拾光文艺出版社；海边的旧书店");
        assertTrue(claims.isEmpty(), "待补充措辞不应被识别为主张：" + claims);
    }

    @Test
    void titleAndDescLengthConstraints() {
        assertThrows(BusinessException.class, () -> validator.validateTitle("一".repeat(31)));
        assertDoesNotThrow(() -> validator.validateTitle("一".repeat(30)));
        assertThrows(BusinessException.class, () -> validator.validateTitle(" "));
        assertThrows(BusinessException.class, () -> validator.validateDesc("太短"));
        assertThrows(BusinessException.class, () -> validator.validateDesc("长".repeat(251)));
        assertDoesNotThrow(() -> validator.validateDesc("字".repeat(150)));
        assertDoesNotThrow(() -> validator.validateDesc("字".repeat(250)));
    }

    @Test
    void contentHashIsStableAndSensitiveToChanges() {
        String h1 = validator.contentHash("标题", "描述", Map.of("material", "棉", "size", "M"));
        String h2 = validator.contentHash("标题", "描述", Map.of("size", "M", "material", "棉"));
        String h3 = validator.contentHash("标题改", "描述", Map.of("material", "棉", "size", "M"));
        assertEquals(64, h1.length());
        assertEquals(h1, h2, "键顺序不影响摘要");
        assertNotEquals(h1, h3, "内容变化摘要必须变化");
    }

    @Test
    void promptGrayBucketDeterministic() {
        double b1 = PromptTemplateService.bucket("PRODUCT:30", "GOODS_TITLE_BOOK", 2);
        double b2 = PromptTemplateService.bucket("PRODUCT:30", "GOODS_TITLE_BOOK", 2);
        assertEquals(b1, b2, 1e-12);
        assertTrue(b1 >= 0 && b1 < 1);
        assertEquals(1.0, PromptTemplateService.bucket(null, "GOODS_TITLE_BOOK", 2), 1e-12);
    }
}
