package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * 内容生成管线步骤 1 · 标题生成。
 * 图书 SCENE=GOODS_TITLE_BOOK（品相｜书名｜版本信息），服装 SCENE=GOODS_TITLE_CLOTHING（品牌 品类 颜色 材质 尺码），
 * 均按「对象键=PRODUCT:{id}」走模板灰度分流，输出经 JSON Schema 与 ≤30 字硬约束校验。
 */
@Component
class ContentTitleStep implements PipelineStep {
    private final PromptTemplateService templates;
    private final ContentValidator validator;

    ContentTitleStep(PromptTemplateService templates, ContentValidator validator) {
        this.templates = templates;
        this.validator = validator;
    }

    @Override public String taskType() { return PipelineTypes.CONTENT; }
    @Override public int order() { return 1; }
    @Override public String name() { return "TITLE_GENERATE"; }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(PipelineContext ctx) {
        String type = ctx.stateText("productType");
        String scene = "BOOK".equals(type) ? "GOODS_TITLE_BOOK" : "GOODS_TITLE_CLOTHING";
        JsonNode facts = ctx.state.get("facts");
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("facts", Json.write(facts));
        PromptTemplateService.Picked picked = templates.pick(scene, "goods_title", "PRODUCT:" + ctx.stateText("productId"));
        AiTaskContext.setTemplateVersion(picked.tag());
        String prompt = PromptTemplateService.renderTemplate(picked.template(), vars);
        Map<String, Object> out = ctx.chatJson(scene, prompt, ContentSchemas.titleSchema());
        String title = out.get("title") == null ? null : String.valueOf(out.get("title")).trim();
        validator.validateTitle(title);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("title", title);
        res.put("usedFields", out.get("used_fields"));
        res.put("claims", out.get("claims"));
        res.put("promptVersion", picked.tag());
        ctx.putState("titleResult", res);
    }
}
