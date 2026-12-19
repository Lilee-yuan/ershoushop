package cn.shiguang.recycle;

import cn.shiguang.common.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** 管理端回收质检定价 + 结算 + 余额。 */
@RestController
class RecycleAdminController {
    private final RecycleAdminService adminService;
    private final BalanceService balanceService;
    private final SalePricingLinkService pricingLink;
    private final WithdrawService withdrawService;
    private final RecycleNotify recycleNotify;

    RecycleAdminController(RecycleAdminService adminService, BalanceService balanceService,
                           SalePricingLinkService pricingLink, WithdrawService withdrawService,
                           RecycleNotify recycleNotify) {
        this.adminService = adminService;
        this.balanceService = balanceService;
        this.pricingLink = pricingLink;
        this.withdrawService = withdrawService;
        this.recycleNotify = recycleNotify;
    }

    /** 回收-销售定价联动预查：读取上个已完成周期的定价因子，返回回收行情联动系数与理由（不写数据）。 */
    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/api/admin/recycle/link-preview")
    Result<?> linkPreview(@RequestParam(required = false) String isbn,
                          @RequestParam(defaultValue = "2") long categoryId) {
        return Result.ok(isbn != null && !isbn.isBlank() ? pricingLink.bookLink(isbn.trim()) : pricingLink.clothingLink(categoryId));
    }

    record InspectBody(String actualGrade, java.math.BigDecimal dealPrice,
                       String inspectionResult, String flawDesc, Map<String, String> condition) {}

    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/api/admin/recycle/orders")
    Result<?> orders(@RequestParam(required = false) String status) {
        return Result.ok(adminService.listOrders(status));
    }

    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/api/admin/recycle/{orderId}")
    Result<?> detail(@PathVariable long orderId) {
        return Result.ok(adminService.orderDetail(orderId));
    }

    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/api/admin/recycle/pending")
    Result<?> pending() {
        return Result.ok(adminService.pendingList());
    }

    @NeedLogin({"ADMIN", "OPERATOR"})
    @PostMapping("/api/admin/recycle/{orderId}/item/{itemId}/inspect")
    Result<?> inspect(@PathVariable long orderId, @PathVariable long itemId, @RequestBody InspectBody body) {
        return Result.ok(adminService.inspect(orderId, itemId,
            new RecycleAdminService.InspectReq(body.actualGrade(), body.dealPrice(), body.inspectionResult(),
                body.flawDesc(), body.condition())));
    }

    @NeedLogin({"ADMIN", "OPERATOR"})
    @PostMapping("/api/admin/recycle/{orderId}/complete")
    Result<?> complete(@PathVariable long orderId) {
        adminService.completeInspection(orderId);
        recycleNotify.quoted(orderId);
        return Result.ok(null);
    }

    @NeedLogin({"ADMIN", "OPERATOR"})
    @PostMapping("/api/admin/recycle/{orderId}/settle")
    Result<?> settle(@PathVariable long orderId) {
        adminService.settle(orderId);
        return Result.ok(null);
    }

    // 会员余额查询（管理端按会员 id 查）。
    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/api/admin/member/{memberId}/balance")
    Result<?> memberBalance(@PathVariable long memberId) {
        return Result.ok(balanceService.balance(memberId));
    }

    record RemarkReq(String remark) {}

    /** 提现申请列表（REQUESTED 待打款 / PAID 已打款 / REJECTED 已驳回）。 */
    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/api/admin/withdraws")
    Result<?> withdraws(@RequestParam(required = false) String status,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "20") int size) {
        return Result.ok(withdrawService.adminList(status, page, size));
    }

    /** 确认已线下/渠道打款（仅 ADMIN）。 */
    @NeedLogin("ADMIN")
    @PostMapping("/api/admin/withdraws/{id}/approve")
    Result<?> approveWithdraw(@CurrentUser Identity user, @PathVariable long id,
                              @RequestBody(required = false) RemarkReq req) {
        return Result.ok(withdrawService.approve(user.id(), id, req == null ? null : req.remark()));
    }

    /** 驳回提现申请并退回余额（仅 ADMIN）。 */
    @NeedLogin("ADMIN")
    @PostMapping("/api/admin/withdraws/{id}/reject")
    Result<?> rejectWithdraw(@CurrentUser Identity user, @PathVariable long id,
                             @RequestBody(required = false) RemarkReq req) {
        return Result.ok(withdrawService.reject(user.id(), id, req == null ? null : req.remark()));
    }
}
