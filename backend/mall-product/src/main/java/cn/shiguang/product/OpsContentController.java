package cn.shiguang.product;

import cn.shiguang.common.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 小程序公开读取的运营内容：首页 Banner、公告、热门搜索词、拾光回声回收统计。匿名可访问。 */
@RestController
@RequestMapping("/api/ops")
class OpsContentController {
    private final OpsService service;

    OpsContentController(OpsService service) {
        this.service = service;
    }

    @GetMapping("/content")
    Result<?> content() {
        return Result.ok(service.content());
    }

    /** 拾光回声：近 7 天回收统计（件数 + 图书/服装平均回收价），供首页信任条展示。 */
    @GetMapping("/echo")
    Result<?> echo() {
        return Result.ok(service.echo());
    }
}
