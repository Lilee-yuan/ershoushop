package cn.shiguang.ai;

import cn.shiguang.common.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * 阶段十 · AI 智能定价管理接口：
 * 策略与自动开关、因子快照、每日建议单（试算/自动生效）、价格试算（三层明细，直接可在 Swagger 演示）、
 * 调价单列表/详情/显式启用、异常单处理（采纳/忽略/改价）、回测、策略周报、价格历史曲线、人工改价、服装入库一次性出价。
 */
@RestController
@RequestMapping("/api/admin/pricing")
@NeedLogin({"ADMIN", "OPERATOR"})
class PricingAdminController {
    private final PricingPolicyService policies;
    private final PricingOrderService orders;
    private final PricingReportService reports;

    PricingAdminController(PricingPolicyService policies, PricingOrderService orders, PricingReportService reports) {
        this.policies = policies;
        this.orders = orders;
        this.reports = reports;
    }

    // ---------- 策略与开关 ----------

    /** 查看定价策略参数（毛利、限幅、库龄阶梯、L2 样本阈值与权重、行情系数、回测与自动开关）。 */
    @GetMapping("/policy")
    Result<?> policy() {
        return Result.ok(policies.view());
    }

    /** 更新策略参数（未传字段保持不变；超出范围返回 10001）。 */
    @PutMapping("/policy")
    Result<?> updatePolicy(@RequestBody Map<String, Object> body) {
        policies.update(body);
        return Result.ok(policies.view());
    }

    record AutoReq(Boolean enabled) {}

    /** 自动执行开关：默认只试算；开启前必须已有通过的回测。 */
    @PostMapping("/auto")
    Result<?> auto(@RequestBody AutoReq req) {
        if (req == null || req.enabled() == null) throw new BusinessException(ErrorCode.INVALID, "缺少 enabled");
        policies.setAuto(req.enabled());
        return Result.ok(policies.view());
    }

    // ---------- 快照 / 每日建议单 ----------

    record SnapshotReq(String businessDate) {}

    /** 立即执行因子快照（不传日期默认今天）。 */
    @PostMapping("/snapshot")
    Result<?> snapshot(@RequestBody(required = false) SnapshotReq req) {
        return Result.ok(orders.snapshot(parseDate(req == null ? null : req.businessDate())));
    }

    record RunReq(String businessDate, List<Long> mockAnomalyProductIds) {}

    /** 生成/刷新当日调价建议单；默认只试算（PENDING）。 */
    @PostMapping("/run")
    Result<?> run(@RequestBody(required = false) RunReq req) {
        return Result.ok(orders.run(parseDate(req == null ? null : req.businessDate()),
                req == null ? null : req.mockAnomalyProductIds()));
    }

    // ---------- 调价单 ----------

    @GetMapping("/orders")
    Result<?> orders(@RequestParam(required = false) String status,
                     @RequestParam(required = false) String businessDate,
                     @RequestParam(required = false) Long productId,
                     @RequestParam(defaultValue = "1") int page,
                     @RequestParam(defaultValue = "20") int size) {
        return Result.ok(orders.listOrders(status, parseDate(businessDate), productId, page, size));
    }

    /** 调价单详情：含三层贡献明细 explain（L1 规则、L2 统计、L3 模型、偏差守卫、限幅）。 */
    @GetMapping("/orders/{id}")
    Result<?> orderDetail(@PathVariable long id) {
        return Result.ok(orders.detail(id));
    }

    /** 显式启用试算单（PENDING → APPLIED，事务内校验原价一致、商品在售/单品在库）。 */
    @PostMapping("/orders/{id}/apply")
    Result<?> apply(@PathVariable long id, @CurrentUser Identity user) {
        return Result.ok(orders.apply(id, user.id()));
    }

    record ResolveReq(String action, BigDecimal price, String note) {}

    /** 异常单处理：action=ADOPT 采纳建议价 / IGNORE 忽略 / REPRICE 改价（price 必填）。 */
    @PostMapping("/orders/{id}/resolve")
    Result<?> resolve(@PathVariable long id, @RequestBody ResolveReq req, @CurrentUser Identity user) {
        return Result.ok(orders.resolve(id, req.action(), req.price(), req.note(), user.id()));
    }

    // ---------- 试算 ----------

    record PreviewReq(Long productId, Long skuId, Boolean mockAnomaly) {}

    /**
     * 价格试算（只读，不写价格、不落调价单）：返回 L1（基准价/品相/库龄阶梯/热销系数/最低毛利）、
     * L2（样本数/P25/P50/P75/权重/冷启动）、L3（异常标记与理由）、偏差守卫、限幅与最终建议价。
     */
    @PostMapping("/preview")
    Result<?> preview(@RequestBody PreviewReq req) {
        if (req == null || req.productId() == null) throw new BusinessException(ErrorCode.INVALID, "缺少 productId");
        return Result.ok(orders.preview(req.productId(), req.skuId(), Boolean.TRUE.equals(req.mockAnomaly())));
    }

    // ---------- 回测与自动执行 ----------

    /** 时间切分回测：前 60 天训练、后 30 天验证，对比统计加权与纯规则误差、覆盖率并记录是否通过。 */
    @PostMapping("/backtest")
    Result<?> backtest() {
        return Result.ok(orders.backtest());
    }

    /** 最近一次回测结果。 */
    @GetMapping("/backtest")
    Result<?> lastBacktest() {
        PricingPolicyService.Policy p = policies.load();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("available", p.lastBacktest != null);
        out.put("passed", p.backtestPassed);
        out.put("autoEnabled", p.autoEnabled);
        if (p.lastBacktest != null) out.put("result", p.lastBacktest);
        return Result.ok(out);
    }

    // ---------- 策略周报 ----------

    record ReportReq(String start, String end) {}

    /** 生成策略周报（SCENE=PRICE_REPORT，Markdown 存档）。 */
    @PostMapping("/reports")
    Result<?> generateReport(@RequestBody(required = false) ReportReq req, @CurrentUser Identity user) {
        return Result.ok(reports.generate(parseDate(req == null ? null : req.start()),
                parseDate(req == null ? null : req.end()), user.id()));
    }

    @GetMapping("/reports")
    Result<?> reports(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        return Result.ok(reports.list(page, size));
    }

    @GetMapping("/reports/{id}")
    Result<?> report(@PathVariable long id) {
        return Result.ok(reports.detail(id));
    }

    // ---------- 价格历史 / 人工改价 / 服装一次性出价 ----------

    /** 价格历史曲线：按商品 + SKU（图书）/ 单品（服装）返回价格变更日志点（含人工改价与调价单触发）。 */
    @GetMapping("/history")
    Result<?> history(@RequestParam Long productId, @RequestParam(required = false) Long skuId,
                      @RequestParam(defaultValue = "100") int limit) {
        return Result.ok(orders.history(productId, skuId, limit));
    }

    record ManualPriceReq(Long productId, Long skuId, BigDecimal price, String reason) {}

    /** 人工直接改价（写 MANUAL 价格变更日志；不会删除已有调价单，旧建议单执行时会因原价不符作废）。 */
    @PostMapping("/manual-price")
    Result<?> manualPrice(@RequestBody ManualPriceReq req, @CurrentUser Identity user) {
        if (req == null || req.productId() == null) throw new BusinessException(ErrorCode.INVALID, "缺少 productId");
        return Result.ok(orders.manualPrice(req.productId(), req.skuId(), req.price(), req.reason(), user.id()));
    }

    /** 服装入库一次性出价（一物一品：参考同类历史成交区间 + 品相系数；同一单品只出价一次）。 */
    @PostMapping("/reprice/{productId}")
    Result<?> reprice(@PathVariable long productId) {
        return Result.ok(orders.priceNewClothing(productId));
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            throw new BusinessException(ErrorCode.INVALID, "日期格式应为 yyyy-MM-dd");
        }
    }
}
