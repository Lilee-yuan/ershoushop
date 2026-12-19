package cn.shiguang.product;

import cn.shiguang.common.CurrentUser;
import cn.shiguang.common.Identity;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/**
 * 评价晒单接口：
 *  - POST /api/review 提交评价（需登录，仅限本人已完结订单，一单一评）；
 *  - GET /api/product/{id}/reviews 商品评价公开分页与统计（AuthConfig 白名单放行）。
 */
@RestController
@RequestMapping("/api")
@NeedLogin
class ReviewController {
    private final ReviewService service;

    ReviewController(ReviewService service) { this.service = service; }

    record ReviewReq(long orderId, int rating, String content, List<String> images, String matchLevel) {}

    @PostMapping("/review")
    Result<?> submit(@CurrentUser Identity user, @RequestBody ReviewReq req) {
        return Result.ok(service.submit(user, req.orderId(), req.rating(), req.content(),
                req.images(), req.matchLevel()));
    }

    @GetMapping("/review/order/{orderId}")
    Result<?> orderReview(@CurrentUser Identity user, @PathVariable long orderId) {
        return Result.ok(service.orderReview(user, orderId));
    }

    @GetMapping("/product/{id}/reviews")
    Result<?> productReviews(@PathVariable long id,
                             @RequestParam(defaultValue = "1") int page,
                             @RequestParam(defaultValue = "10") int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 20) size = 10;
        return Result.ok(service.productReviews(id, page, size));
    }
}
