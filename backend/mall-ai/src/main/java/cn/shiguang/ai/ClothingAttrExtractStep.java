package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * 服装管线步骤 1 · 多模态属性提取。
 * 通过 chatJson 让多模态 LLM 输出品类/品牌/颜色/材质/尺码/风格/瑕疵描述及每字段置信度，
 * 枚举字段给出候选值表（来自 category_attr_dict），输出必须通过 JSON Schema 校验。
 * Prompt 模板：SCENE=CLOTHING_ATTR_EXTRACT，NAME=extract。
 */
@Component
class ClothingAttrExtractStep implements PipelineStep {
    static final List<String> ATTR_KEYS = List.of("kind", "brand", "color", "material", "size", "style", "flawDesc");
    private final AttrDictionaryService dict;
    private final PromptTemplateService templates;

    ClothingAttrExtractStep(AttrDictionaryService dict, PromptTemplateService templates) {
        this.dict = dict;
        this.templates = templates;
    }

    @Override public String taskType() { return PipelineTypes.CLOTHING; }
    @Override public int order() { return 0; }
    @Override public String name() { return "ATTR_EXTRACT"; }

    @Override
    public void execute(PipelineContext ctx) {
        List<String> images = ctx.imageUrls();
        if (images.isEmpty()) throw new IllegalStateException("imageUrls 不能为空");
        Map<String, List<String>> all = dict.all();
        List<String> kinds = nonEmpty(all.get("kind"), List.of("外套", "上衣", "裤装", "裙装"));
        List<String> styles = nonEmpty(all.get("style"), List.of("通勤", "休闲", "复古", "运动"));

        String candidates = String.join("；", all.entrySet().stream()
                .map(e -> e.getKey() + "=" + String.join("/", e.getValue())).toList());
        String text = ctx.inputText("text");
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("candidates", candidates);
        vars.put("images", String.join(", ", images));
        vars.put("text", text == null ? "" : text);
        String prompt = templates.render("CLOTHING_ATTR_EXTRACT", "extract", vars);

        // mock 测试钩子：由输入 mockLowConfidenceFields 指定低置信字段。
        if (ctx.mock) {
            JsonNode low = ctx.inputNode("mockLowConfidenceFields");
            if (low != null && low.isArray() && !low.isEmpty()) {
                List<String> fields = new ArrayList<>();
                for (JsonNode n : low) fields.add(n.asText());
                prompt += (fields.contains("*") ? " [mock-low-confidence]" : " [mock-low-confidence:" + String.join(",", fields) + "]");
            }
        }

        Map<String, Object> schema = new LinkedHashMap<>();
        List<String> required = new ArrayList<>(ATTR_KEYS);
        Map<String, Object> props = new LinkedHashMap<>();
        for (String key : ATTR_KEYS) {
            Map<String, Object> def = new LinkedHashMap<>();
            def.put("type", "string");
            switch (key) {
                case "kind" -> { def.put("enum", kinds); def.put("default", kinds.get(0)); }
                case "style" -> { def.put("enum", styles); def.put("default", styles.get(0)); }
                case "brand" -> def.put("default", "优衣库");
                case "color" -> def.put("default", "藏青");
                case "material" -> def.put("default", "纯棉");
                case "size" -> def.put("default", "M");
                default -> def.put("default", "袖口轻微磨损");
            }
            props.put(key, def);
            required.add(key + "Confidence");
            props.put(key + "Confidence", new LinkedHashMap<>(Map.of("type", "number", "default", 0.92)));
        }
        schema.put("required", required);
        schema.put("properties", props);

        Map<String, Object> out = ctx.chatJson("GOODS_CLOTHING_ATTR", prompt, schema);
        Map<String, Object> rawAttrs = new LinkedHashMap<>();
        Map<String, Object> confidences = new LinkedHashMap<>();
        for (String key : ATTR_KEYS) {
            rawAttrs.put(key, out.get(key) == null ? null : String.valueOf(out.get(key)));
            Object c = out.get(key + "Confidence");
            confidences.put(key, c instanceof Number n ? n.doubleValue() : 0.0);
        }
        ctx.putState("rawAttrs", rawAttrs);
        ctx.putState("confidences", confidences);
    }

    private List<String> nonEmpty(List<String> v, List<String> fallback) {
        return v == null || v.isEmpty() ? fallback : v;
    }
}
