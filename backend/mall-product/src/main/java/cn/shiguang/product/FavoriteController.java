package cn.shiguang.product;

import cn.shiguang.common.CurrentUser;
import cn.shiguang.common.Identity;
import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 会员收藏与浏览足迹接口：需会员登录，仅能读写自己的收藏与足迹。 */
@RestController
@RequestMapping("/api")
@NeedLogin
class FavoriteController {
    private final MemberEngagementService service;

    FavoriteController(MemberEngagementService service) {
        this.service = service;
    }

    @GetMapping("/favorite")
    Result<?> favorites(@CurrentUser Identity user,
                        @RequestParam(defaultValue = "1") int page,
                        @RequestParam(defaultValue = "20") int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        return Result.ok(service.favorites(user, page, size));
    }

    @GetMapping("/favorite/status")
    Result<?> status(@CurrentUser Identity user, @RequestParam long productId) {
        return Result.ok(service.favoriteStatus(user, productId));
    }

    @PostMapping("/favorite/{productId}")
    Result<?> add(@CurrentUser Identity user, @PathVariable long productId) {
        return Result.ok(service.addFavorite(user, productId));
    }

    @DeleteMapping("/favorite/{productId}")
    Result<?> remove(@CurrentUser Identity user, @PathVariable long productId) {
        return Result.ok(service.removeFavorite(user, productId));
    }

    @GetMapping("/history")
    Result<?> history(@CurrentUser Identity user,
                      @RequestParam(defaultValue = "1") int page,
                      @RequestParam(defaultValue = "20") int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        return Result.ok(service.history(user, page, size));
    }

    @PostMapping("/history/{productId}")
    Result<?> recordView(@CurrentUser Identity user, @PathVariable long productId) {
        return Result.ok(service.recordView(user, productId));
    }

    @DeleteMapping("/history/{productId}")
    Result<?> removeHistory(@CurrentUser Identity user, @PathVariable long productId) {
        return Result.ok(service.removeHistory(user, productId));
    }

    @DeleteMapping("/history")
    Result<?> clearHistory(@CurrentUser Identity user) {
        return Result.ok(service.clearHistory(user));
    }
}
