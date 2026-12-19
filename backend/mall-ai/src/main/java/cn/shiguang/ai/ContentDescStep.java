package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * 内容生成管线步骤 2 · 描述优化。
 * 硬约束：150~250 字、只基于事实、缺失写「待补充」、瑕疵如实披露、禁止编造笔记/附件/赠品/奖项。
 * 模板内置 2 正例 + 1 反例（SCENE=GOODS_DESC_BOOK / GOODS_DESC_CLOTHING）。
 */
@Component
class ContentDescStep implements PipelineStep {
    private final PromptTemplateService templates;
    private final ContentValidator validator;

    ContentDescStep(PromptTemplateService templates, ContentValidator validator) {
        this.templates = templates;
        this.validator = validator;
    }

    @Override public String taskType() { return PipelineTypes.CONTENT; }
    @Override public int order() { return 2; }
    @Override public String name() { return "DESC_GENERATE"; }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(PipelineContext ctx) {
        String type = ctx.stateText("productType");
        String scene = "BOOK".equals(type) ? "GOODS_DESC_BOOK" : "GOODS_DESC_CLOTHING";
        JsonNode facts = ctx.state.get("facts");
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("facts", Json.write(facts));
        PromptTemplateService.Picked picked = templates.pick(scene, "goods_desc", "PRODUCT:" + ctx.stateText("productId"));
        AiTaskContext.setTemplateVersion(picked.tag());
        String prompt = PromptTemplateService.renderTemplate(picked.template(), vars);
        Map<String, Object> out = ctx.chatJson(scene, prompt, ContentSchemas.descSchema());
        String desc = out.get("desc") == null ? null : String.valueOf(out.get("desc")).trim();
        validator.validateDesc(desc);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("desc", desc);
        res.put("usedFields", out.get("used_fields"));
        res.put("promptVersion", picked.tag());
        ctx.putState("descResult", res);
    }
}
