package cn.shiguang.trade;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CurrentUser;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** 购物车接口，需会员登录。 */
@RestController
@RequestMapping("/api/cart")
@NeedLogin
class CartController {
    private final CartService service;

    CartController(CartService service) { this.service = service; }

    record AddReq(long productId, Long skuId, int quantity) {}
    record UpdateReq(Integer quantity, Boolean selected) {}
    record SelectionReq(List<Long> ids, Boolean selected) {}
    record BatchRemoveReq(List<Long> ids) {}

    @PostMapping
    Result<?> add(@CurrentUser Identity user, @RequestBody AddReq req) {
        service.add(user, req.productId(), req.skuId(), req.quantity());
        return Result.ok(null);
    }

    @GetMapping
    Result<?> list(@CurrentUser Identity user) {
        return Result.ok(service.list(user));
    }

    @PutMapping("/{id}")
    Result<?> update(@CurrentUser Identity user, @PathVariable long id, @RequestBody UpdateReq req) {
        service.update(user, id, req.quantity(), req.selected());
        return Result.ok(null);
    }

    /** 批量勾选/取消勾选（全选操作一次请求完成）。 */
    @PutMapping("/selection")
    Result<?> select(@CurrentUser Identity user, @RequestBody SelectionReq req) {
        if (req.selected() == null) throw new BusinessException(ErrorCode.INVALID);
        service.updateSelection(user, req.ids(), req.selected());
        return Result.ok(null);
    }

    /** 批量删除购物车条目（删除所选/清除失效一次请求完成）。 */
    @PostMapping("/batch-remove")
    Result<?> batchRemove(@CurrentUser Identity user, @RequestBody BatchRemoveReq req) {
        service.deleteBatch(user, req.ids());
        return Result.ok(null);
    }

    @DeleteMapping("/{id}")
    Result<?> delete(@CurrentUser Identity user, @PathVariable long id) {
        service.delete(user, id);
        return Result.ok(null);
    }

    @GetMapping("/checkout")
    Result<?> checkout(@CurrentUser Identity user) {
        return Result.ok(service.checkout(user));
    }

    @GetMapping("/summary")
    Result<?> summary(@CurrentUser Identity user) {
        return Result.ok(service.summary(user));
    }
}
