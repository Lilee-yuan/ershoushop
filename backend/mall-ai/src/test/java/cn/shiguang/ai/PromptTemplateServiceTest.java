package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PromptTemplateServiceTest {
    @Test
    void renderReplacesVariables() {
        String out = PromptTemplateService.renderTemplate(
                "请为《{{title}}》写 {{wordCount}} 字简介，作者是 {{author}}。",
                Map.of("title", "活着", "wordCount", "150", "author", "余华"));
        assertEquals("请为《活着》写 150 字简介，作者是 余华。", out);
    }

    @Test
    void renderRepeatsSameVariable() {
        String out = PromptTemplateService.renderTemplate("{{x}} 和 {{x}}", Map.of("x", "A"));
        assertEquals("A 和 A", out);
    }

    @Test
    void missingVariableThrowsBusinessException() {
        var e = assertThrows(BusinessException.class,
                () -> PromptTemplateService.renderTemplate("{{title}} 与 {{missing}}", Map.of("title", "A")));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
    }

    @Test
    void valueWithDollarIsLiteral() {
        String out = PromptTemplateService.renderTemplate("{{x}}", Map.of("x", "$100.5"));
        assertEquals("$100.5", out);
    }
}
