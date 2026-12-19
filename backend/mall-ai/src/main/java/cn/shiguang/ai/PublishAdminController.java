package cn.shiguang.ai;

import cn.shiguang.common.*;
import org.springframework.web.bind.annotation.*;

/**
 * 阶段九 · 审核后显式发布接口：
 * 手工入库确认（图书入库/服装 PENDING→IN_STOCK，幂等防重复入库）、显式发布上架/内容修订、发布状态查询。
 */
@RestController
@RequestMapping("/api/admin/ai/publish")
@NeedLogin({"ADMIN", "OPERATOR"})
class PublishAdminController {
    private final PublishService publish;

    PublishAdminController(PublishService publish) { this.publish = publish; }

    record InboundReq(Long skuId, Integer quantity) {}

    /** 手工入库确认：图书需 skuId+quantity，服装自动 1 件并转 IN_STOCK；同一商品只可确认一次。 */
    @PostMapping("/{productId}/inbound")
    Result<?> inbound(@PathVariable long productId, @RequestBody(required = false) InboundReq req) {
        Long skuId = req == null ? null : req.skuId();
        Integer quantity = req == null ? null : req.quantity();
        return Result.ok(publish.inboundConfirm(productId, skuId, quantity));
    }

    /** 显式发布：DRAFT→ON_SALE（上架，商城可见）；已上架商品仅接受新的已审内容修订（纯文案，不触发入库）。 */
    @PostMapping("/{productId}")
    Result<?> publish(@PathVariable long productId) {
        return Result.ok(publish.publish(productId));
    }

    /** 发布状态：商品状态、入库确认、库存/单品状态、内容版本与批准摘要。 */
    @GetMapping("/{productId}/status")
    Result<?> status(@PathVariable long productId) {
        return Result.ok(publish.status(productId));
    }
}
