package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 内容生成管线步骤 3 · 属性补全（仅服装缺失属性）。
 * 用已有图片与已知属性让 LLM 给候选规范值 + 置信度：≥阈值（默认 0.7）写入候选字段，
 * 低于阈值留空并进入低置信清单，审核工作台可见；任何候选都只写 pending_attrs，不直接覆盖正式属性。
 */
@Component
class ContentAttrFillStep implements PipelineStep {
    private static final List<String> KNOWN_KEYS = List.of("kind", "brand", "color", "material", "size", "gradeLabel", "flawDesc");

    private final PromptTemplateService templates;
    private final AttrDictionaryService dict;
    private final double threshold;

    ContentAttrFillStep(PromptTemplateService templates, AttrDictionaryService dict,
                        @Value("${ai.pipeline.confidence-threshold:0.7}") double threshold) {
        this.templates = templates;
        this.dict = dict;
        this.threshold = threshold;
    }

    @Override public String taskType() { return PipelineTypes.CONTENT; }
    @Override public int order() { return 3; }
    @Override public String name() { return "ATTR_FILL"; }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(PipelineContext ctx) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("filled", new LinkedHashMap<String, Object>());
        res.put("lowConfidenceFields", new ArrayList<String>());
        res.put("confidences", new LinkedHashMap<String, Object>());
        res.put("candidates", new LinkedHashMap<String, Object>());
        res.put("evidence", new LinkedHashMap<String, Object>());
        res.put("promptVersion", null);

        if (!"CLOTHING".equals(ctx.stateText("productType"))) {
            ctx.putState("attrResult", res);
            return;
        }
        JsonNode facts = ctx.state.path("facts");
        List<String> missing = new ArrayList<>();
        JsonNode missingNode = facts.path("missingAttrs");
        if (missingNode.isArray()) for (JsonNode n : missingNode) missing.add(n.asText());
        if (missing.isEmpty()) {
            // 已知属性完整，无需补全。
            res.put("skipped", true);
            ctx.putState("attrResult", res);
            return;
        }

        Map<String, Object> known = new LinkedHashMap<>();
        for (String k : KNOWN_KEYS) {
            JsonNode v = facts.get(k);
            if (v != null && !v.isNull() && !v.asText().isBlank()) known.put(k, v.asText());
        }
        Map<String, List<String>> all = dict.all();
        StringBuilder candTable = new StringBuilder();
        for (String k : missing) {
            List<String> vals = all.get(k);
            if (vals != null && !vals.isEmpty()) candTable.append(k).append("=").append(String.join("/", vals)).append("; ");
        }

        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("missing", String.join(",", missing));
        vars.put("known", Json.write(known));
        vars.put("candidates", candTable.toString());
        vars.put("facts", Json.write(facts));
        PromptTemplateService.Picked picked = templates.pick("GOODS_ATTR_FILL", "goods_attr_fill",
                "PRODUCT:" + ctx.stateText("productId"));
        AiTaskContext.setTemplateVersion(picked.tag());
        String prompt = PromptTemplateService.renderTemplate(picked.template(), vars);
        if (ctx.mock) {
            JsonNode low = ctx.inputNode("mockLowConfidenceFields");
            if (low != null && low.isArray() && !low.isEmpty()) {
                List<String> fields = new ArrayList<>();
                for (JsonNode n : low) fields.add(n.asText());
                prompt += fields.contains("*") ? " [mock-low-confidence]"
                        : " [mock-low-confidence:" + String.join(",", fields) + "]";
            }
        }
        Map<String, Object> out = ctx.chatJson("GOODS_ATTR_FILL", prompt, ContentSchemas.attrSchema());
        Map<String, Object> rawCandidates = out.get("candidates") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Map<String, Object> rawConf = out.get("confidences") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        Map<String, Object> rawEvidence = out.get("evidence") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();

        Map<String, Object> filled = new LinkedHashMap<>();
        Map<String, Object> confidences = new LinkedHashMap<>();
        Map<String, Object> candidates = new LinkedHashMap<>();
        Map<String, Object> evidence = new LinkedHashMap<>();
        List<String> lowFields = new ArrayList<>();
        for (var e : rawCandidates.entrySet()) {
            String key = e.getKey();
            String value = e.getValue() == null ? null : String.valueOf(e.getValue()).trim();
            if (value == null || value.isBlank() || "待补充".equals(value)) continue;
            double conf = rawConf.get(key) instanceof Number n ? n.doubleValue() : 0.0;
            candidates.put(key, value);
            confidences.put(key, conf);
            if (rawEvidence.get(key) != null) evidence.put(key, rawEvidence.get(key));
            if (conf >= threshold) filled.put(key, value);
            else lowFields.add(key);
        }
        res.put("filled", filled);
        res.put("lowConfidenceFields", lowFields);
        res.put("confidences", confidences);
        res.put("candidates", candidates);
        res.put("evidence", evidence);
        res.put("promptVersion", picked.tag());
        ctx.putState("attrResult", res);
    }
}
