package cn.shiguang.ai;

import cn.shiguang.common.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** 管理端 AI 商品管线接口：发起任务、任务列表/详情/重跑、REVIEW 列表与人工修正、属性字典与 mock OCR 规则。 */
@RestController
@RequestMapping("/api/admin/ai/pipeline")
@NeedLogin({"ADMIN", "OPERATOR"})
class AiPipelineAdminController {
    private final AiTaskPipeline pipeline;
    private final AttrDictionaryService dict;

    AiPipelineAdminController(AiTaskPipeline pipeline, AttrDictionaryService dict) {
        this.pipeline = pipeline;
        this.dict = dict;
    }

    record CreateTaskReq(String taskType, String sourceKey, Integer inputVersion, Map<String, Object> input) {}

    /** 上传图片后发起管线：立即返回 PENDING 任务，后台线程池异步执行，不阻塞上传接口。 */
    @PostMapping("/tasks")
    Result<?> create(@RequestBody CreateTaskReq req) {
        ObjectNode input = req.input() == null ? null : Json.mapper.valueToTree(req.input());
        return Result.ok(pipeline.create(req.taskType(), req.sourceKey(), req.inputVersion(), input));
    }

    @GetMapping("/tasks")
    Result<?> list(@RequestParam(defaultValue = "1") int page,
                   @RequestParam(defaultValue = "20") int size,
                   @RequestParam(required = false) String status,
                   @RequestParam(required = false) String taskType) {
        if (page < 1 || size < 1 || size > 100) throw new BusinessException(ErrorCode.INVALID);
        return Result.ok(pipeline.list(status, taskType, page, size));
    }

    @GetMapping("/tasks/{id}")
    Result<?> detail(@PathVariable long id) {
        return Result.ok(pipeline.detail(id));
    }

    @PostMapping("/tasks/{id}/rerun")
    Result<?> rerun(@PathVariable long id) {
        return Result.ok(pipeline.rerun(id));
    }

    @GetMapping("/reviews")
    Result<?> reviews() {
        return Result.ok(pipeline.pendingReviews());
    }

    record ResolveReq(String result, Map<String, Object> correctedData) {}

    /** 人工审核：PASS/MODIFY 后任务从断点续跑转 SUCCESS；REJECT 转 FAILED 终态。 */
    @PostMapping("/tasks/{taskId}/review")
    Result<?> resolve(@PathVariable long taskId, @RequestBody ResolveReq req, @CurrentUser Identity user) {
        return Result.ok(pipeline.resolve(taskId, req.result(), req.correctedData(), user.id()));
    }

    record RecycleIsbnReq(Long recycleOrderId, Long itemId, String imageUrl) {}

    /** 回收单质检环节「拍照识别 ISBN 一键补录」：仅回填 recycle_item 的 ISBN/书名/作者，不建商品不建库存。 */
    @PostMapping("/recycle-isbn")
    Result<?> recycleIsbn(@RequestBody RecycleIsbnReq req) {
        if (req.recycleOrderId() == null || req.itemId() == null
                || req.imageUrl() == null || req.imageUrl().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID, "recycleOrderId/itemId/imageUrl 均必填");
        }
        ObjectNode input = Json.mapper.createObjectNode();
        input.putArray("imageUrls").add(req.imageUrl());
        input.put("mode", "QC_BACKFILL");
        input.put("recycleOrderId", req.recycleOrderId());
        input.put("itemId", req.itemId());
        return Result.ok(pipeline.create(PipelineTypes.BOOK,
                "RECYCLE-ITEM:" + req.recycleOrderId() + ":" + req.itemId(), null, input));
    }

    // ---------- 属性字典（管理端可维护） ----------

    @GetMapping("/attr-dict")
    Result<?> attrDict() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("canonical", dict.all());
        out.put("synonyms", dict.synonyms());
        return Result.ok(out);
    }

    record CanonicalReq(String attrKey, String canonicalValue, Integer sortNo) {}

    @PostMapping("/attr-dict")
    Result<?> addCanonical(@RequestBody CanonicalReq req) {
        dict.addCanonical(req.attrKey(), req.canonicalValue(), req.sortNo());
        return Result.ok(dict.all());
    }

    record SynonymReq(String attrKey, String synonym, String canonicalValue) {}

    @PostMapping("/attr-dict/synonym")
    Result<?> addSynonym(@RequestBody SynonymReq req) {
        dict.addSynonym(req.attrKey(), req.synonym(), req.canonicalValue());
        return Result.ok(dict.synonyms());
    }

    // ---------- Mock OCR 规则（仅测试/联调） ----------

    record MockOcrReq(String imageUrl, List<String> barcodes, List<String> texts, Integer failTimes) {}

    @PostMapping("/mock-ocr")
    Result<?> mockOcr(@RequestBody MockOcrReq req) {
        pipeline.upsertMockOcrRule(req.imageUrl(), req.barcodes(), req.texts(), req.failTimes());
        return Result.ok(null);
    }
}
