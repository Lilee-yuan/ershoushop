package cn.shiguang.ai;

import cn.shiguang.common.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * 阶段九 · 人工审核工作台接口：
 * 待审列表（阶段八低置信 REVIEW + 阶段九 AI 内容待确认）、通过/修改后通过/驳回、审核效率统计。
 */
@RestController
@RequestMapping("/api/admin/ai/review")
@NeedLogin({"ADMIN", "OPERATOR"})
class ReviewAdminController {
    private final ContentReviewService reviews;

    ReviewAdminController(ContentReviewService reviews) { this.reviews = reviews; }

    /** 待审列表：source=PIPELINE（阶段八管线低置信/修订）| CONTENT（阶段九内容生成与人工编辑）| 空=全部。 */
    @GetMapping("/workbench")
    Result<?> workbench(@RequestParam(required = false) String source,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "20") int size) {
        return Result.ok(reviews.workbench(source, page, size));
    }

    record DecideReq(String result, Map<String, Object> correctedData) {}

    /** 审核结论：PASS 通过 / MODIFY 修改后通过 / REJECT 驳回；记录审核人、版本、修正内容、耗时。 */
    @PostMapping("/{reviewId}/decide")
    Result<?> decide(@PathVariable long reviewId, @RequestBody DecideReq req, @CurrentUser Identity user) {
        return Result.ok(reviews.decide(reviewId, req.result(), req.correctedData(), user.id()));
    }

    /** 审核效率统计：通过率、人工修正率、AI 建议采纳率、平均审核耗时。 */
    @GetMapping("/stats")
    Result<?> stats() {
        return Result.ok(reviews.stats());
    }
}
