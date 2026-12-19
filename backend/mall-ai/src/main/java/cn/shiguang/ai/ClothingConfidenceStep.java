package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 服装管线步骤 3 · 置信度评估。
 * 每字段置信度低于阈值（ai.pipeline.confidence-threshold，默认 0.7）或未命中属性字典 → 低置信字段清单进 REVIEW。
 * 人工在 REVIEW 中修正的字段会在此处覆盖原值并视为置信度 1.0，重新评估通过后继续后续步骤（断点续跑）。
 */
@Component
class ClothingConfidenceStep implements PipelineStep {
    private final AttrDictionaryService dict;
    private final double threshold;

    ClothingConfidenceStep(AttrDictionaryService dict,
                           @Value("${ai.pipeline.confidence-threshold:0.7}") double threshold) {
        this.dict = dict;
        this.threshold = threshold;
    }

    @Override public String taskType() { return PipelineTypes.CLOTHING; }
    @Override public int order() { return 2; }
    @Override public String name() { return "CONFIDENCE_CHECK"; }

    @Override
    @SuppressWarnings("unchecked")
    public void execute(PipelineContext ctx) {
        Map<String, Object> attrs = ctx.state.has("attrs") && ctx.state.get("attrs").isObject()
                ? new LinkedHashMap<>(Json.mapper.convertValue(ctx.state.get("attrs"), Map.class)) : new LinkedHashMap<>();
        Map<String, Object> confidences = ctx.state.has("confidences") && ctx.state.get("confidences").isObject()
                ? new LinkedHashMap<>(Json.mapper.convertValue(ctx.state.get("confidences"), Map.class)) : new LinkedHashMap<>();
        List<String> unmapped = ctx.state.has("unmapped") && ctx.state.get("unmapped").isArray()
                ? new ArrayList<>(Json.mapper.convertValue(ctx.state.get("unmapped"), List.class)) : new ArrayList<>();

        // 应用人工修正：修正字段跳过置信度阈值，并重新走字典映射（无法映射时保留人工原值）。
        for (String key : ClothingAttrExtractStep.ATTR_KEYS) {
            String corrected = ctx.corrected(key);
            if (corrected == null) continue;
            String value = corrected.trim();
            if (ClothingAttrNormalizeStep.isDictionaryAttr(key)) {
                String normalized = dict.normalize(key, value);
                value = normalized == null ? value : normalized;
            } else if ("size".equals(key)) {
                value = value.toUpperCase(Locale.ROOT);
            }
            attrs.put(key, value);
            confidences.put(key, 1.0);
            unmapped.remove(key);
        }
        String correctedGrade = ctx.corrected("grade");
        String grade = correctedGrade != null ? correctedGrade.trim().toUpperCase(Locale.ROOT)
                : (ctx.inputText("selfGrade") == null ? "GOOD" : ctx.inputText("selfGrade").trim().toUpperCase(Locale.ROOT));
        if (!BookValidateDedupStep.GRADES.contains(grade)) {
            throw new BusinessException(ErrorCode.INVALID, "grade 不在允许范围：" + grade);
        }

        ctx.putState("attrs", attrs);
        ctx.putState("confidences", confidences);
        ctx.putState("unmapped", unmapped);
        ctx.putState("grade", grade);

        List<String> low = new ArrayList<>();
        for (String key : ClothingAttrExtractStep.ATTR_KEYS) {
            Object cv = confidences.get(key);
            double conf = cv instanceof Number n ? n.doubleValue() : 0.0;
            if (conf < threshold || unmapped.contains(key)) low.add(key);
        }
        ctx.putState("lowConfidenceFields", low);
        ctx.putState("threshold", threshold);
        if (!low.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("lowConfidenceFields", low);
            data.put("attrs", attrs);
            data.put("confidences", confidences);
            data.put("unmapped", unmapped);
            throw new ReviewException("LOW_CONFIDENCE", "字段置信度低于阈值 " + threshold + " 或未能映射到属性字典，请人工确认", data);
        }
    }
}
