package cn.shiguang.product;

import cn.shiguang.common.NeedLogin;
import cn.shiguang.common.Result;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 阶段十六 · 管理端运营配置接口（员工登录 ADMIN/OPERATOR）：首页 Banner、公告、热搜词增删改查。 */
@RestController
@RequestMapping("/api/admin/ops")
@NeedLogin({"ADMIN", "OPERATOR"})
class OpsContentAdminController {
    private final OpsService service;

    OpsContentAdminController(OpsService service) {
        this.service = service;
    }

    @GetMapping("/content")
    Result<?> content() {
        return Result.ok(service.adminContent());
    }

    @PostMapping("/banners")
    Result<?> createBanner(@RequestBody OpsService.BannerReq req) {
        return Result.ok(service.createBanner(req));
    }

    @PutMapping("/banners/{id}")
    Result<?> updateBanner(@PathVariable long id, @RequestBody OpsService.BannerReq req) {
        return Result.ok(service.updateBanner(id, req));
    }

    @DeleteMapping("/banners/{id}")
    Result<?> deleteBanner(@PathVariable long id) {
        return Result.ok(service.deleteBanner(id));
    }

    @PostMapping("/notices")
    Result<?> createNotice(@RequestBody OpsService.NoticeReq req) {
        return Result.ok(service.createNotice(req));
    }

    @PutMapping("/notices/{id}")
    Result<?> updateNotice(@PathVariable long id, @RequestBody OpsService.NoticeReq req) {
        return Result.ok(service.updateNotice(id, req));
    }

    @DeleteMapping("/notices/{id}")
    Result<?> deleteNotice(@PathVariable long id) {
        return Result.ok(service.deleteNotice(id));
    }

    @PostMapping("/hot-keywords")
    Result<?> createKeyword(@RequestBody OpsService.KeywordReq req) {
        return Result.ok(service.createKeyword(req));
    }

    @PutMapping("/hot-keywords/{id}")
    Result<?> updateKeyword(@PathVariable long id, @RequestBody OpsService.KeywordReq req) {
        return Result.ok(service.updateKeyword(id, req));
    }

    @DeleteMapping("/hot-keywords/{id}")
    Result<?> deleteKeyword(@PathVariable long id) {
        return Result.ok(service.deleteKeyword(id));
    }
}
