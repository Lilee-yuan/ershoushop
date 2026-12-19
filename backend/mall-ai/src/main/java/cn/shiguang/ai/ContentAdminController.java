package cn.shiguang.ai;

import cn.shiguang.common.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/**
 * 阶段九 · AI 内容生成管理接口：
 * 单条/批量生成（异步走 ai_task，逐条独立成功/失败）、待审内容查看与人工编辑、模板版本对比。
 */
@RestController
@RequestMapping("/api/admin/ai/content")
@NeedLogin({"ADMIN", "OPERATOR"})
class ContentAdminController {
    private final GoodsContentService content;
    private final AiTaskPipeline pipeline;

    ContentAdminController(GoodsContentService content, AiTaskPipeline pipeline) {
        this.content = content;
        this.pipeline = pipeline;
    }

    record GenerateReq(Long productId, String mockClaim, List<String> mockLowConfidenceFields) {}

    /** 单条生成：为指定商品创建 GOODS_CONTENT_GENERATE 任务（标题/描述/属性补全），立即返回 PENDING。 */
    @PostMapping("/generate")
    Result<?> generate(@RequestBody GenerateReq req) {
        if (req.productId() == null) throw new BusinessException(ErrorCode.INVALID, "productId 必填");
        return Result.ok(content.generate(req.productId(), options(req.mockClaim(), req.mockLowConfidenceFields())));
    }

    record BatchReq(List<Long> productIds, String mockClaim, List<String> mockLowConfidenceFields) {}

    /** 批量生成：按商品 IDs 批量创建独立任务，逐条独立成功/失败。 */
    @PostMapping("/batch-generate")
    Result<?> batch(@RequestBody BatchReq req) {
        return Result.ok(content.batchGenerate(req.productIds(), options(req.mockClaim(), req.mockLowConfidenceFields())));
    }

    private Map<String, Object> options(String mockClaim, List<String> low) {
        Map<String, Object> opts = new LinkedHashMap<>();
        if (mockClaim != null && !mockClaim.isBlank()) opts.put("mockClaim", mockClaim);
        if (low != null && !low.isEmpty()) opts.put("mockLowConfidenceFields", low);
        return opts;
    }

    /** 内容生成任务列表（taskType=GOODS_CONTENT_GENERATE）。 */
    @GetMapping("/tasks")
    Result<?> tasks(@RequestParam(defaultValue = "1") int page,
                    @RequestParam(defaultValue = "20") int size,
                    @RequestParam(required = false) String status) {
        if (page < 1 || size < 1 || size > 100) throw new BusinessException(ErrorCode.INVALID);
        return Result.ok(pipeline.list(status, PipelineTypes.CONTENT, page, size));
    }

    /** 待审内容查看：正式字段与 pending_* 隔离对照、批准状态与当前待审记录。 */
    @GetMapping("/{productId}/pending")
    Result<?> pending(@PathVariable long productId) {
        return Result.ok(content.pendingDetail(productId));
    }

    record EditReq(String title, String desc, Map<String, Object> attrs) {}

    /** 人工编辑待审内容（不改正式字段）：版本 +1，旧待审与旧批准失效，生成 MANUAL 待审记录。 */
    @PostMapping("/{productId}/pending")
    Result<?> editPending(@PathVariable long productId, @RequestBody EditReq req) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", req.title());
        body.put("desc", req.desc());
        body.put("attrs", req.attrs());
        return Result.ok(content.editPending(productId, body));
    }

    record CompareReq(Long productId, String scene, Integer versionA, Integer versionB) {}

    /** 模板版本对比：同一商品用两版模板各生成一次返回对照（人工评估用）。 */
    @PostMapping("/compare")
    Result<?> compare(@RequestBody CompareReq req) {
        if (req.productId() == null) throw new BusinessException(ErrorCode.INVALID, "productId 必填");
        return Result.ok(content.compare(req.productId(), req.scene(), req.versionA(), req.versionB()));
    }
}
