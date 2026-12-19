package cn.shiguang.recycle;

import cn.shiguang.common.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** 回收单用户端接口。 */
@RestController
@RequestMapping("/api/recycle")
class RecycleController {
    private final RecycleService service;
    private final BalanceService balanceService;
    private final WithdrawService withdrawService;

    RecycleController(RecycleService service, BalanceService balanceService, WithdrawService withdrawService) {
        this.service = service;
        this.balanceService = balanceService;
        this.withdrawService = withdrawService;
    }

    record CreateBody(String channel, List<RecycleService.ItemReq> items) {}
    record EstimateBody(List<RecycleService.ItemReq> items) {}
    record WithdrawBody(java.math.BigDecimal amount, String accountType, String accountInfo) {}

    /** 在线估价：逐件返回书名/品类、基础价、品相系数、行情联动理由与预估回收价，不落库、无需登录。 */
    @PostMapping("/estimate")
    Result<?> estimate(@RequestBody EstimateBody body) {
        return Result.ok(service.estimate(body == null ? null : body.items()));
    }

    @NeedLogin
    @PostMapping("/order")
    Result<?> create(@CurrentUser Identity user, @RequestBody CreateBody body) {
        return Result.ok(service.create(user, body.channel(), body.items()));
    }

    @NeedLogin
    @GetMapping("/order")
    Result<?> list(@CurrentUser Identity user) {
        return Result.ok(service.list(user));
    }

    @NeedLogin
    @GetMapping("/order/{id}")
    Result<?> detail(@CurrentUser Identity user, @PathVariable long id) {
        return Result.ok(service.detail(user, id));
    }

    @NeedLogin
    @PostMapping("/order/{id}/confirm-accept")
    Result<?> confirmAccept(@CurrentUser Identity user, @PathVariable long id) {
        service.confirmAccept(user, id);
        return Result.ok(null);
    }

    @NeedLogin
    @PostMapping("/order/{id}/confirm-reject")
    Result<?> confirmReject(@CurrentUser Identity user, @PathVariable long id) {
        service.confirmReject(user, id);
        return Result.ok(null);
    }

    // 会员余额与流水（复用 BalanceService）。
    @NeedLogin
    @GetMapping("/balance")
    Result<?> balance(@CurrentUser Identity user) {
        return Result.ok(balanceService.balance(user.id()));
    }

    @NeedLogin
    @GetMapping("/balance/logs")
    Result<?> balanceLogs(@CurrentUser Identity user) {
        return Result.ok(balanceService.logs(user.id()));
    }

    /** 申请余额提现：提交即扣减余额并冻结，运营审核打款后完成（驳回退回余额）。 */
    @NeedLogin
    @PostMapping("/withdraw")
    Result<?> withdraw(@CurrentUser Identity user, @RequestBody WithdrawBody body) {
        return Result.ok(withdrawService.apply(user, body.amount(), body.accountType(), body.accountInfo()));
    }

    /** 我的提现申请记录（最近 50 条）。 */
    @NeedLogin
    @GetMapping("/withdraws")
    Result<?> withdraws(@CurrentUser Identity user) {
        return Result.ok(withdrawService.myList(user));
    }
}
