package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 图书管线步骤 3 · 标准化。
 * 字段规范化（书名/作者/出版社去空白、全角转半角），并用 LLM chatJson 从图书子分类候选中推断分类。
 * Prompt 模板：SCENE=CATEGORY_CLASSIFY，NAME=classify（prompt_template 表驱动）。
 * 模型输出必须通过 JSON Schema 校验（分类 ID 必须在候选枚举内）。
 */
@Component
class BookStandardizeStep implements PipelineStep {
    private final JdbcTemplate db;
    private final PromptTemplateService templates;

    BookStandardizeStep(JdbcTemplate db, PromptTemplateService templates) {
        this.db = db;
        this.templates = templates;
    }

    @Override public String taskType() { return PipelineTypes.BOOK; }
    @Override public int order() { return 2; }
    @Override public String name() { return "STANDARDIZE"; }

    @Override
    public void execute(PipelineContext ctx) {
        JsonNode master = ctx.state.get("master");
        String title = master != null && master.isObject() ? PipelineSupport.normalizeText(master.path("title").asText(null)) : null;
        String author = master != null && master.isObject() ? PipelineSupport.normalizeText(master.path("author").asText(null)) : null;
        String publisher = master != null && master.isObject() ? PipelineSupport.normalizeText(master.path("publisher").asText(null)) : null;
        Map<String, Object> standard = new LinkedHashMap<>();
        standard.put("title", title);
        standard.put("author", author);
        standard.put("publisher", publisher);
        ctx.putState("standard", standard);

        long bookRoot = PipelineSupport.rootCategoryId(db, "图书");
        if (ctx.isQcBackfill() && ctx.state.path("masterMissing").asBoolean(false)) {
            // 质检补录只回填 ISBN，不推断分类。
            ctx.putState("categoryId", null);
            ctx.putState("categoryInferred", "SKIPPED");
            return;
        }

        List<Map<String, Object>> cats = PipelineSupport.leafCategories(db, bookRoot);
        List<String> ids = cats.stream().map(c -> String.valueOf(c.get("id"))).toList();
        String candidates = String.join("；", cats.stream()
                .map(c -> c.get("id") + "=" + c.get("name")).toList());

        // 人工修正的分类优先。
        String correctedCategory = ctx.corrected("categoryId");
        if (correctedCategory != null) {
            if (!ids.contains(correctedCategory)) {
                throw new ReviewException("INVALID_CATEGORY", "人工修正的分类不在候选内：" + correctedCategory,
                        Map.of("candidates", ids));
            }
            ctx.putState("categoryId", Long.parseLong(correctedCategory));
            ctx.putState("categoryInferred", "MANUAL");
            return;
        }

        String intro = master != null && master.isObject() ? master.path("intro").asText("") : "";
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("title", title == null ? "" : title);
        vars.put("author", author == null ? "" : author);
        vars.put("publisher", publisher == null ? "" : publisher);
        vars.put("intro", intro == null ? "" : intro);
        vars.put("candidates", candidates);
        String prompt = templates.render("CATEGORY_CLASSIFY", "classify", vars);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("required", List.of("categoryId", "confidence"));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("categoryId", new LinkedHashMap<>(Map.of("type", "string", "enum", ids)));
        props.put("confidence", new LinkedHashMap<>(Map.of("type", "number", "default", 0.9)));
        schema.put("properties", props);

        Map<String, Object> out = ctx.chatJson("GOODS_BOOK_CATEGORY", prompt, schema);
        String categoryId = String.valueOf(out.get("categoryId"));
        if (!ids.contains(categoryId)) {
            throw new BusinessException(ErrorCode.AI_FAILED, "分类推断结果不在候选内：" + categoryId);
        }
        ctx.putState("categoryId", Long.parseLong(categoryId));
        ctx.putState("categoryInferred", "LLM");
        ctx.putState("categoryConfidence", out.get("confidence"));
    }
}
