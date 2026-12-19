package cn.shiguang.trade;

import cn.shiguang.common.CurrentUser;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import org.springframework.web.bind.annotation.*;

/** 订单接口：下单、列表（page/游标）、详情、取消、确认收货、申请退款。需会员登录。 */
@RestController
@RequestMapping("/api/order")
@NeedLogin
class OrderController {
    private final OrderService service;
    private final RefundService refundService;

    OrderController(OrderService service, RefundService refundService) {
        this.service = service;
        this.refundService = refundService;
    }

    record PlaceReq(String requestKey, long addressId, String checkoutToken) {}

    record RefundApplyReq(String reason) {}

    @PostMapping
    Result<?> place(@CurrentUser Identity user, @RequestBody PlaceReq req) {
        return Result.ok(service.place(user, req.requestKey(), req.addressId(), req.checkoutToken()));
    }

    /** 订单列表：page 深分页兼容；推荐游标分页 cursor=上一页最后一条订单 id（传 cursor 时忽略 page）。 */
    @GetMapping
    Result<?> list(@CurrentUser Identity user,
                   @RequestParam(required = false) String status,
                   @RequestParam(required = false) Long cursor,
                   @RequestParam(defaultValue = "1") int page,
                   @RequestParam(defaultValue = "20") int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        return Result.ok(service.list(user, status, cursor, page, size));
    }

    @GetMapping("/{id}")
    Result<?> detail(@CurrentUser Identity user, @PathVariable long id) {
        return Result.ok(service.detail(user, id));
    }

    @PostMapping("/{id}/cancel")
    Result<?> cancel(@CurrentUser Identity user, @PathVariable long id) {
        if (!service.cancel(user, id)) {
            // 查单确认已支付时，先提交到账与库存变更再拒绝取消。
            throw new BusinessException(ErrorCode.CONFLICT, "订单已支付，无法取消，请刷新后申请退款");
        }
        return Result.ok(null);
    }

    @PostMapping("/{id}/confirm")
    Result<?> confirm(@CurrentUser Identity user, @PathVariable long id) {
        service.confirm(user, id);
        return Result.ok(null);
    }

    /** 会员申请整单退款（待管理员审核；已支付订单可申请，同一订单同时仅允许一笔有效退款）。 */
    @PostMapping("/{id}/refund-apply")
    Result<?> applyRefund(@CurrentUser Identity user, @PathVariable long id,
                          @RequestBody(required = false) RefundApplyReq req) {
        return Result.ok(refundService.applyByMember(user, id, req == null ? null : req.reason()));
    }
}
