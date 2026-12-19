package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 内容生成管线步骤 0 · 加载商品事实数据（图书主数据/SKU 或服装单品属性），并带入 mock 测试钩子。 */
@Component
class ContentLoadStep implements PipelineStep {
    private final ContentFactsService factsService;

    ContentLoadStep(ContentFactsService factsService) { this.factsService = factsService; }

    @Override public String taskType() { return PipelineTypes.CONTENT; }
    @Override public int order() { return 0; }
    @Override public String name() { return "CONTENT_LOAD"; }

    @Override
    public void execute(PipelineContext ctx) {
        String pidText = ctx.inputText("productId");
        if (pidText == null || pidText.isBlank()) throw new BusinessException(ErrorCode.INVALID, "productId 不能为空");
        long productId;
        try { productId = Long.parseLong(pidText.trim()); }
        catch (NumberFormatException e) { throw new BusinessException(ErrorCode.INVALID, "productId 非法"); }
        Map<String, Object> facts = factsService.build(productId);
        String hook = ctx.inputText("mockClaim");
        if (hook != null && !hook.isBlank()) facts.put("hookClaim", hook.trim());
        ctx.putState("facts", facts);
        ctx.putState("productId", productId);
        ctx.putState("productType", facts.get("productType"));
    }
}
