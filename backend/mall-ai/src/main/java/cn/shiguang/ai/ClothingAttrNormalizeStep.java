package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.stereotype.Component;

/**
 * 服装管线步骤 2 · 属性标准化。
 * 把模型原始输出映射到类目属性字典：规范值精确 → 同义词表（藏青→深蓝、纯棉→棉）→ 包含匹配；
 * 未命中字典的字段保留原值并标记 UNMAPPED，交由置信度步骤转人工 REVIEW。
 */
@Component
class ClothingAttrNormalizeStep implements PipelineStep {
    private final AttrDictionaryService dict;

    ClothingAttrNormalizeStep(AttrDictionaryService dict) { this.dict = dict; }

    @Override public String taskType() { return PipelineTypes.CLOTHING; }
    @Override public int order() { return 1; }
    @Override public String name() { return "ATTR_NORMALIZE"; }

    @Override
    public void execute(PipelineContext ctx) {
        JsonNode raw = ctx.state.path("rawAttrs");
        JsonNode confNode = ctx.state.path("confidences");
        Map<String, Object> attrs = new LinkedHashMap<>();
        Map<String, Object> confidences = new LinkedHashMap<>();
        List<String> unmapped = new ArrayList<>();

        for (String key : ClothingAttrExtractStep.ATTR_KEYS) {
            Object rawVal = raw.isObject() && raw.has(key) && !raw.get(key).isNull() ? raw.get(key).asText() : null;
            String value = rawVal == null ? null : rawVal.toString().trim();
            if (value != null && value.isEmpty()) value = null;
            if (value != null && isDictionaryAttr(key)) {
                String normalized = dict.normalize(key, value);
                if (normalized == null) {
                    // 未命中字典：保留原值以便人工审核，不静默丢弃。
                    attrs.put(key, value);
                    unmapped.add(key);
                } else {
                    attrs.put(key, normalized);
                }
            } else {
                if (value != null && "size".equals(key)) value = value.toUpperCase(Locale.ROOT);
                attrs.put(key, value);
            }
            JsonNode c = confNode.isObject() ? confNode.get(key) : null;
            confidences.put(key, c != null && c.isNumber() ? c.asDouble() : 0.0);
        }
        ctx.putState("attrs", attrs);
        ctx.putState("confidences", confidences);
        ctx.putState("unmapped", unmapped);
    }

    static boolean isDictionaryAttr(String key) {
        return List.of("kind", "color", "material", "size", "style").contains(key);
    }
}
