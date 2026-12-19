package cn.shiguang.ai;

import cn.shiguang.common.BizLogger;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.ProductChangedEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 智能定价编排：因子快照、每日建议单生成、价格试算、回测、显式执行、异常单处理、人工改价、价格历史。
 *
 * 关键约束：
 * - LLM（L3）只增加复核标记，不参与价格计算、不解除任何确定性层的人工标记；
 * - 每次调价/试算/异常识别/周报调用均经 LlmClient 落入 ai_call_log（scene=PRICE_*）；
 * - 默认只试算（PENDING），需回测通过且人工开启 auto_enabled 后正常单才自动生效；
 * - 执行时用 task.original_price 与当前价乐观比较，人工改价或冲突时旧任务作废（CONFLICT），绝不覆盖；
 * - 同一业务日+定价对象唯一：同日重跑不重复调价；图书只改目标 SKU 并重算展示价，服装只改在库单品。
 */
@Service
class PricingOrderService {
    private static final Logger log = LoggerFactory.getLogger(PricingOrderService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final PricingPolicyService policyService;
    private final PricingFactorService factorService;
    private final PricingEngine engine;
    private final PricingAnomalyService anomalyService;
    private final ApplicationEventPublisher events;

    PricingOrderService(JdbcTemplate db, TransactionTemplate tx, PricingPolicyService policyService,
                        PricingFactorService factorService, PricingEngine engine,
                        PricingAnomalyService anomalyService, ApplicationEventPublisher events) {
        this.db = db;
        this.tx = tx;
        this.policyService = policyService;
        this.factorService = factorService;
        this.engine = engine;
        this.anomalyService = anomalyService;
        this.events = events;
    }

    // ==================== 1. 因子快照 ====================

    Map<String, Object> snapshot(LocalDate businessDate) {
        LocalDate date = businessDate == null ? LocalDate.now() : businessDate;
        PricingPolicyService.Policy policy = policyService.load();
        int objects = 0, cold = 0;
        List<ObjectRefRow> rows = new ArrayList<>();
        for (PricingFactorService.ObjectRef ref : factorService.eligibleObjects()) {
            PricingFactorService.PricingObject o = factorService.load(ref.productType(), ref.productId(), ref.skuId(), date, false);
            boolean coldStart = o.dealSamples90d() < policy.l2MinSamples;
            if (coldStart) cold++;
            rows.add(new ObjectRefRow(o, coldStart));
            objects++;
        }
        tx.executeWithoutResult(status -> {
            db.update("DELETE FROM price_factor_snapshot WHERE business_date=?", date);
            for (ObjectRefRow row : rows) {
                PricingFactorService.PricingObject o = row.o();
                db.update("""
                    INSERT INTO price_factor_snapshot(business_date,product_id,sku_id,stock_qty,age_days,sales_30d,sales_90d,
                        market_price,recycle_cost,product_type,item_code,grade,category_id,isbn,current_price,cost_qty,
                        deal_samples_90d,deal_avg_90d,cold_start)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, date, o.productId(), o.skuId(), o.stockQty(), o.ageDays(), o.sales30d(), o.sales90d(),
                    o.marketPrice(), o.unitCost(), o.productType(), o.itemCode(), o.grade(), o.categoryId(),
                    o.isbn(), o.currentPrice(), o.costQty(), o.dealSamples90d(), o.dealAvg90d(), row.coldStart());
            }
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("businessDate", date.toString());
        out.put("objects", objects);
        out.put("coldStart", cold);
        out.put("ruleObjects", objects - cold);
        return out;
    }

    private record ObjectRefRow(PricingFactorService.PricingObject o, boolean coldStart) {}

    // ==================== 2. 每日建议单生成（默认只试算） ====================

    Map<String, Object> run(LocalDate businessDate, Collection<Long> mockAnomalyProductIds) {
        LocalDate date = businessDate == null ? LocalDate.now() : businessDate;
        Integer existing = db.queryForObject("SELECT COUNT(*) FROM price_factor_snapshot WHERE business_date=?", Integer.class, date);
        boolean snapshotGenerated = false;
        if (existing == null || existing == 0) {
            snapshot(date);
            snapshotGenerated = true;
        }
        Set<Long> mockSet = mockAnomalyProductIds == null ? Set.of() : new HashSet<>(mockAnomalyProductIds);
        PricingPolicyService.Policy policy = policyService.load();
        List<Map<String, Object>> rows = db.queryForList(
            "SELECT * FROM price_factor_snapshot WHERE business_date=? ORDER BY id", date);
        int created = 0, refreshed = 0, skipped = 0, applied = 0, pending = 0, manual = 0, noChange = 0, conflicted = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String type = String.valueOf(row.get("product_type"));
            long productId = ((Number) row.get("product_id")).longValue();
            Long skuId = row.get("sku_id") == null ? null : ((Number) row.get("sku_id")).longValue();
            Map<String, Object> one = processRow(type, productId, skuId, date, policy, mockSet.contains(productId));
            String outcome = String.valueOf(one.get("outcome"));
            switch (outcome) {
                case "CREATED" -> created++;
                case "REFRESHED" -> refreshed++;
                case "SKIPPED" -> skipped++;
                case "NO_CHANGE" -> noChange++;
                case "CONFLICT_RECALC" -> { conflicted++; refreshed++; }
                default -> { }
            }
            String status = String.valueOf(one.get("status"));
            if ("APPLIED".equals(status)) applied++;
            else if ("PENDING".equals(status)) pending++;
            else if ("MANUAL_REVIEW".equals(status)) manual++;
            items.add(one);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("businessDate", date.toString());
        out.put("snapshotGenerated", snapshotGenerated);
        out.put("objects", rows.size());
        out.put("created", created);
        out.put("refreshed", refreshed);
        out.put("conflictRecalculated", conflicted);
        out.put("skipped", skipped);
        out.put("noChange", noChange);
        out.put("pending", pending);
        out.put("applied", applied);
        out.put("manualReview", manual);
        out.put("autoEnabled", policy.autoEnabled && policy.backtestPassed);
        out.put("items", items);
        return out;
    }

    /** 单个定价对象：生成或刷新调价单（同日同对象唯一）；已生效/已忽略/已处理则跳过。 */
    private Map<String, Object> processRow(String type, long productId, Long skuId, LocalDate date,
                                           PricingPolicyService.Policy policy, boolean mockAnomaly) {
        String key = pricingKey(type, productId, skuId);
        Map<String, Object> existing = first("SELECT * FROM price_adjust_task WHERE business_date=? AND pricing_key=?", date, key);
        if (existing != null) {
            String st = String.valueOf(existing.get("status"));
            boolean resolved = existing.get("resolved_at") != null;
            if ("APPLIED".equals(st) || "IGNORED".equals(st) || ("MANUAL_REVIEW".equals(st) && resolved)) {
                return itemOf(existing, "SKIPPED", "当日已处理，跳过（同日重跑不重复调价）");
            }
        }
        PricingFactorService.PricingObject obj = factorService.load(type, productId, skuId, date, true);
        boolean conflictRecalc = existing != null && "CONFLICT".equals(String.valueOf(existing.get("status")));
        if (existing != null && !conflictRecalc) {
            BigDecimal orig = PricingPolicyService.dec(existing.get("original_price"));
            if (orig != null && obj.currentPrice() != null && orig.compareTo(obj.currentPrice()) != 0) {
                conflictRecalc = true; // 现价已变化（人工改价/其它任务），按新现价重算
            }
        }
        // 演示/测试注入的 L3 异常信号在当日重跑时保持粘性，避免正常重跑把已转人工的异常单刷新回试算。
        boolean effectiveMock = mockAnomaly || (existing != null && aiFlag(existing, "mockAnomaly"));
        Evaluation ev = evaluate(obj, policy, effectiveMock);
        if (!ev.result.manual && ev.result.suggested != null && obj.currentPrice() != null
                && ev.result.suggested.compareTo(obj.currentPrice()) == 0) {
            if (existing != null && "PENDING".equals(String.valueOf(existing.get("status")))) {
                db.update("UPDATE price_adjust_task SET status='IGNORED',resolution='IGNORE',resolution_note=?,resolved_at=NOW(3) WHERE id=?",
                    "重算后建议价与现价一致，无需调价", existing.get("id"));
            }
            return itemOf(existing, "NO_CHANGE", "建议价与现价一致，无需调价");
        }
        String status;
        if (ev.result.manual || ev.result.suggested == null) {
            status = "MANUAL_REVIEW";
        } else if (policy.autoEnabled && policy.backtestPassed) {
            status = "APPLIED"; // 满足条件后由执行事务实际改价
        } else {
            status = "PENDING";
        }
        boolean autoApply = "APPLIED".equals(status);
        String explainJson = Json.write(ev.explain);
        String[] ids = new String[1];
        final boolean recalc = conflictRecalc;
        tx.executeWithoutResult(s -> {
            if (existing == null) {
                String taskNo = "PA" + date.format(DAY) + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
                db.update("""
                    INSERT INTO price_adjust_task(task_no,business_date,pricing_key,trigger_type,product_id,product_type,sku_id,item_code,
                        original_price,l1_price,l2_price,suggested_price,status,reason_code,ai_anomaly,ai_reason,explain_json)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, taskNo, date, key, "DAILY", productId, type, skuId, obj.itemCode(), obj.currentPrice(),
                    ev.result.l1, ev.result.l2, ev.result.suggested, autoApply ? "PENDING" : status, ev.result.reasonCode,
                    ev.anomaly.anomaly(), trunc(ev.anomaly.reason(), 1000), explainJson);
                ids[0] = String.valueOf(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
            } else {
                // 试算/转人工未处理/冲突单：原位刷新（修正原价为当前价，保留业务日唯一键）。
                db.update("""
                    UPDATE price_adjust_task SET original_price=?, l1_price=?, l2_price=?, suggested_price=?, status=?,
                        reason_code=?, ai_anomaly=?, ai_reason=?, explain_json=?,
                        resolution=CASE WHEN ? THEN NULL ELSE resolution END,
                        resolution_note=CASE WHEN ? THEN ? ELSE resolution_note END
                    WHERE id=? AND status IN ('PENDING','MANUAL_REVIEW','CONFLICT')
                    """, obj.currentPrice(), ev.result.l1, ev.result.l2, ev.result.suggested, autoApply ? "PENDING" : status,
                    ev.result.reasonCode, ev.anomaly.anomaly(), trunc(ev.anomaly.reason(), 1000), explainJson,
                    recalc, recalc, recalc ? "原价已变化，按当前价重算" : null, existing.get("id"));
                ids[0] = String.valueOf(existing.get("id"));
            }
        });
        String outcome = existing == null ? "CREATED" : (recalc ? "CONFLICT_RECALC" : "REFRESHED");
        Map<String, Object> detail;
        if (autoApply) {
            // 先写入 PENDING 再在同一事务内执行，执行过程与其他入口共用乐观校验。
            Map<String, Object> one = new LinkedHashMap<>();
            ApplyOutcome ao = tx.execute(s -> applyInTx(Long.parseLong(ids[0]), null, null, null, null, false));
            if (ao.errorCode != null) {
                detail = detail(Long.parseLong(ids[0]));
                detail.putAll(itemMeta(one, outcome, "AUTO_APPLY_BLOCKED：" + ao.errorMessage));
            } else {
                detail = detail(Long.parseLong(ids[0]));
                detail.putAll(itemMeta(one, outcome, "自动执行已生效"));
            }
            return detail;
        }
        detail = detail(Long.parseLong(ids[0]));
        detail.putAll(itemMeta(new LinkedHashMap<>(), outcome, "MANUAL_REVIEW".equals(status) ? "转人工复核" : "试算待启用"));
        return detail;
    }

    private Map<String, Object> itemMeta(Map<String, Object> target, String outcome, String note) {
        target.put("outcome", outcome);
        target.put("note", note);
        return target;
    }

    private Map<String, Object> itemOf(Map<String, Object> existing, String outcome, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (existing != null) {
            m.put("taskId", String.valueOf(existing.get("id")));
            m.put("taskNo", existing.get("task_no"));
            m.put("productId", String.valueOf(existing.get("product_id")));
            m.put("productType", existing.get("product_type"));
            m.put("skuId", existing.get("sku_id") == null ? null : String.valueOf(existing.get("sku_id")));
            m.put("status", existing.get("status"));
            m.put("originalPrice", PricingEngine.money(PricingPolicyService.dec(existing.get("original_price"))));
            m.put("suggestedPrice", PricingEngine.money(PricingPolicyService.dec(existing.get("suggested_price"))));
            m.put("reasonCode", existing.get("reason_code"));
        } else {
            m.put("status", "NO_CHANGE");
        }
        m.put("outcome", outcome);
        m.put("note", note);
        return m;
    }

    // ==================== 3. 定价评估（确定性层 + L3 异常） ====================

    private record Evaluation(PricingEngine.Result result, PricingAnomalyService.Outcome anomaly, Map<String, Object> explain) {}

    private Evaluation evaluate(PricingFactorService.PricingObject obj, PricingPolicyService.Policy policy, boolean mockAnomaly) {
        PricingEngine.Result res = engine.evaluate(obj.toInput(), policy);
        @SuppressWarnings("unchecked")
        Map<String, Object> det = (Map<String, Object>) res.explain.get("deterministic");
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("productId", obj.productId());
        facts.put("skuId", obj.skuId());
        facts.put("itemCode", obj.itemCode());
        facts.put("productType", obj.productType());
        facts.put("title", obj.title());
        facts.put("grade", obj.grade());
        facts.put("currentPrice", PricingEngine.money(obj.currentPrice()));
        facts.put("basePrice", PricingEngine.money(res.basePrice));
        facts.put("l1Price", PricingEngine.money(res.l1));
        facts.put("l2Price", PricingEngine.money(res.l2));
        facts.put("deterministicPrice", PricingEngine.money(res.deterministic));
        facts.put("suggestedPrice", PricingEngine.money(res.suggested));
        facts.put("floorPrice", PricingEngine.money(res.floorPrice));
        facts.put("deviationRate", det == null ? null : det.get("deviationFromCurrent"));
        facts.put("deviationLimit", policy.deviationLimit.toPlainString());
        facts.put("deviationExceeded", det != null && Boolean.TRUE.equals(det.get("deviationExceeded")));
        facts.put("stockQty", obj.stockQty());
        facts.put("ageDays", obj.ageDays());
        facts.put("sales30d", obj.sales30d());
        facts.put("sales90d", obj.sales90d());
        facts.put("historySamples", obj.dealSamples90d());
        facts.put("historyAvg", PricingEngine.money(obj.dealAvg90d()));
        facts.put("marketPrice", PricingEngine.money(obj.marketPrice()));
        facts.put("coldStart", res.coldStart);
        facts.put("hotSale", res.hot);
        facts.put("slowMoving", res.flags.contains("SLOW_MOVING"));
        facts.put("costAvailable", obj.unitCost() != null && obj.unitCost().signum() > 0);
        facts.put("manualFlags", new ArrayList<>(res.flags));
        facts.put("trend", trendText(obj.historyPrices()));
        facts.put("mockAnomaly", mockAnomaly);

        PricingAnomalyService.Outcome anomaly = anomalyService.analyze(facts,
                ("BOOK".equals(obj.productType()) ? "BOOK_SKU:" : "CLOTHING_ITEM:") + obj.productId());
        // 合并 L3：模型只能增加复核，不能解除确定性标记、不能改价。
        Map<String, Object> explain = new LinkedHashMap<>(res.explain);
        explain.put("l3", anomaly.toMap());
        explain.put("mockAnomaly", mockAnomaly);
        List<String> flags = new ArrayList<>(res.flags);
        List<String> reasons = new ArrayList<>(res.manualReasons);
        boolean manual = res.manual;
        String reasonCode = res.reasonCode;
        if (anomaly.anomaly()) {
            flags.add(anomaly.ok() ? "AI_ANOMALY" : "AI_INVALID");
            reasons.add(anomaly.ok() ? "L3 模型标记异常（" + anomaly.severity() + "）：" + anomaly.reason()
                    : "L3 模型输出无效或调用失败，暂停自动执行并转人工：" + anomaly.error());
            if (!manual) {
                manual = true;
                reasonCode = anomaly.ok() ? "AI_ANOMALY" : "AI_INVALID";
            }
        }
        explain.put("flags", flags);
        explain.put("manualReasons", reasons);
        explain.put("manual", manual);
        explain.put("reasonCode", reasonCode);
        // 同步回结果对象，供调价单落库。
        res.manual = manual;
        res.reasonCode = reasonCode;
        res.flags.clear();
        res.flags.addAll(flags);
        return new Evaluation(res, anomaly, explain);
    }

    private static String trendText(List<BigDecimal> history) {
        if (history == null || history.isEmpty()) return "近90天无同款同品相净成交记录";
        BigDecimal min = Collections.min(history), max = Collections.max(history);
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal p : history) sum = sum.add(p);
        BigDecimal avg = sum.divide(BigDecimal.valueOf(history.size()), 2, RoundingMode.HALF_UP);
        return "近90天同款同品相净成交 " + history.size() + " 笔，区间 " + min.toPlainString() + "~" + max.toPlainString()
                + "，均价 " + avg.toPlainString();
    }

    // ==================== 4. 价格试算（只读，不写价不落单） ====================

    Map<String, Object> preview(long productId, Long skuId, boolean mockAnomaly) {
        Map<String, Object> p = factorService.productRow(productId);
        String type = String.valueOf(p.get("product_type"));
        Long effectiveSku = "BOOK".equals(type) ? skuId : null;
        if ("BOOK".equals(type) && effectiveSku == null) {
            throw new BusinessException(ErrorCode.INVALID, "图书试算需传 skuId（图书按 SKU 定价）");
        }
        PricingFactorService.PricingObject obj = factorService.load(type, productId, effectiveSku, LocalDate.now(), false);
        PricingPolicyService.Policy policy = policyService.load();
        Evaluation ev = evaluate(obj, policy, mockAnomaly);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("preview", true);
        out.put("written", false);
        out.put("productId", String.valueOf(productId));
        out.put("productType", type);
        out.put("skuId", effectiveSku == null ? null : String.valueOf(effectiveSku));
        out.put("itemCode", obj.itemCode());
        out.put("title", obj.title());
        out.put("grade", obj.grade());
        out.put("currentPrice", PricingEngine.money(obj.currentPrice()));
        out.put("marketPrice", PricingEngine.money(obj.marketPrice()));
        out.put("unitCost", PricingEngine.money(obj.unitCost()));
        out.put("costQty", obj.costQty());
        out.put("ageDays", obj.ageDays());
        out.put("stockQty", obj.stockQty());
        out.put("sales30d", obj.sales30d());
        out.put("sales90d", obj.sales90d());
        out.put("historySamples", obj.dealSamples90d());
        out.put("historyAvg", PricingEngine.money(obj.dealAvg90d()));
        out.put("coldStart", obj.dealSamples90d() < policy.l2MinSamples);
        out.put("costBatches", factorService.batches(productId, effectiveSku));
        out.put("l1Price", PricingEngine.money(ev.result.l1));
        out.put("l2Price", PricingEngine.money(ev.result.l2));
        out.put("deterministicPrice", PricingEngine.money(ev.result.deterministic));
        out.put("suggestedPrice", PricingEngine.money(ev.result.suggested));
        out.put("manual", ev.result.manual);
        out.put("reasonCode", ev.result.reasonCode);
        out.put("flags", ev.result.flags);
        out.put("manualReasons", ev.explain.get("manualReasons"));
        out.put("l1", ev.explain.get("l1"));
        out.put("l2", ev.explain.get("l2"));
        out.put("l3", ev.explain.get("l3"));
        out.put("deterministic", ev.explain.get("deterministic"));
        out.put("smoothing", ev.explain.get("smoothing"));
        out.put("policy", ev.explain.get("policy"));
        out.put("projectedStatus", ev.result.manual ? "MANUAL_REVIEW" : "APPLICABLE");
        return out;
    }

    // ==================== 5. 执行 / 异常处理 / 人工改价 ====================

    private record ApplyOutcome(Map<String, Object> data, String errorCode, String errorMessage) {}

    Map<String, Object> apply(long taskId, Long actorId) {
        ApplyOutcome ao = tx.execute(s -> applyInTx(taskId, actorId, null, null, "人工显式启用试算单", true));
        if (ao.errorCode != null) throw new BusinessException(ErrorCode.valueOf(ao.errorCode), ao.errorMessage);
        return ao.data;
    }

    Map<String, Object> resolve(long taskId, String action, BigDecimal price, String note, Long actorId) {
        String act = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ADOPT", "IGNORE", "REPRICE").contains(act)) {
            throw new BusinessException(ErrorCode.INVALID, "处理动作仅支持 ADOPT（采纳）/ IGNORE（忽略）/ REPRICE（改价）");
        }
        Map<String, Object> task = first("SELECT * FROM price_adjust_task WHERE id=?", taskId);
        if (task == null) throw new BusinessException(ErrorCode.MISSING, "调价单不存在");
        if (!"MANUAL_REVIEW".equals(String.valueOf(task.get("status")))) {
            throw new BusinessException(ErrorCode.CONFLICT, "仅转人工的异常单可处理（当前状态 " + task.get("status") + "）");
        }
        if (task.get("resolved_at") != null) throw new BusinessException(ErrorCode.CONFLICT, "异常单已处理，不可重复操作");
        if ("IGNORE".equals(act)) {
            tx.executeWithoutResult(s -> db.update("""
                UPDATE price_adjust_task SET status='IGNORED', resolution='IGNORE', resolution_note=?, resolved_by=?, resolved_at=NOW(3)
                WHERE id=? AND status='MANUAL_REVIEW' AND resolved_at IS NULL
                """, trunc(note, 255), actorId, taskId));
            return detail(taskId);
        }
        if ("ADOPT".equals(act)) {
            if (task.get("suggested_price") == null) {
                throw new BusinessException(ErrorCode.INVALID, "该异常单没有建议价（如缺少成本），请使用改价（REPRICE）");
            }
            ApplyOutcome ao = tx.execute(s -> applyInTx(taskId, actorId, "ADOPT", null, trunc(note, 255), false));
            if (ao.errorCode != null) throw new BusinessException(ErrorCode.valueOf(ao.errorCode), ao.errorMessage);
            return ao.data;
        }
        // REPRICE：人工改价，必须给出大于 0 的价格。
        if (price == null || price.signum() <= 0) throw new BusinessException(ErrorCode.INVALID, "改价必须提供大于 0 的价格");
        if (price.scale() > 2 && price.stripTrailingZeros().scale() > 2) throw new BusinessException(ErrorCode.INVALID, "价格最多保留两位小数");
        BigDecimal p = price.setScale(2, RoundingMode.HALF_UP);
        if (p.compareTo(new BigDecimal("999999.99")) > 0) throw new BusinessException(ErrorCode.INVALID, "价格超出允许范围");
        ApplyOutcome ao = tx.execute(s -> applyInTx(taskId, actorId, "REPRICE", p, trunc(note, 255), false));
        if (ao.errorCode != null) throw new BusinessException(ErrorCode.valueOf(ao.errorCode), ao.errorMessage);
        return ao.data;
    }

    /**
     * 执行事务（调用方通过 TransactionTemplate 包裹）：加锁读取任务与定价对象，乐观比较原价后写入新价与价格日志。
     * 冲突（现价 != 原价）时把任务置为 CONFLICT 并在事务提交后由调用方抛错，保证不覆盖人工改价。
     */
    private ApplyOutcome applyInTx(long taskId, Long actorId, String resolution, BigDecimal overridePrice,
                                   String note, boolean explicit) {
        Map<String, Object> task = first("SELECT * FROM price_adjust_task WHERE id=? FOR UPDATE", taskId);
        if (task == null) return new ApplyOutcome(null, "MISSING", "调价单不存在");
        String status = String.valueOf(task.get("status"));
        if ("APPLIED".equals(status)) return new ApplyOutcome(null, "CONFLICT", "调价单已生效，不重复执行（同日不重复调价）");
        if ("IGNORED".equals(status)) return new ApplyOutcome(null, "CONFLICT", "调价单已忽略，不可执行");
        if ("CONFLICT".equals(status)) return new ApplyOutcome(null, "CONFLICT", "调价单已因价格冲突作废，请重算后再执行");
        if ("MANUAL_REVIEW".equals(status) && resolution == null) {
            return new ApplyOutcome(null, "INVALID", "调价单已转人工，请在异常单中采纳/忽略/改价");
        }
        if ("MANUAL_REVIEW".equals(status) && task.get("resolved_at") != null) {
            return new ApplyOutcome(null, "CONFLICT", "异常单已处理，不可重复操作");
        }
        long productId = ((Number) task.get("product_id")).longValue();
        String type = String.valueOf(task.get("product_type"));
        Long skuId = task.get("sku_id") == null ? null : ((Number) task.get("sku_id")).longValue();
        String itemCode = task.get("item_code") == null ? null : String.valueOf(task.get("item_code"));
        BigDecimal original = PricingPolicyService.dec(task.get("original_price"));
        BigDecimal suggested = PricingPolicyService.dec(task.get("suggested_price"));
        BigDecimal target = overridePrice != null ? overridePrice : suggested;
        if (target == null) return new ApplyOutcome(null, "INVALID", "建议价为空，请使用改价（REPRICE）指定价格");
        if (target.signum() <= 0) return new ApplyOutcome(null, "INVALID", "执行价格必须大于 0");

        Map<String, Object> product = first("SELECT * FROM product WHERE id=? FOR UPDATE", productId);
        if (product == null) return new ApplyOutcome(null, "MISSING", "商品不存在");
        if (!"ON_SALE".equals(String.valueOf(product.get("status")))) {
            return new ApplyOutcome(null, "CONFLICT", "商品当前非在售状态（" + product.get("status") + "），不能执行调价");
        }
        BigDecimal current;
        if ("BOOK".equals(type)) {
            Map<String, Object> sku = first("SELECT sale_price FROM book_sku WHERE sku_id=? AND product_id=? FOR UPDATE", skuId, productId);
            if (sku == null) return new ApplyOutcome(null, "MISSING", "图书 SKU 不存在");
            current = PricingPolicyService.dec(sku.get("sale_price"));
        } else {
            Map<String, Object> item = first("SELECT status FROM clothing_item WHERE product_id=? FOR UPDATE", productId);
            if (item == null) return new ApplyOutcome(null, "MISSING", "服装单品不存在");
            if (!"IN_STOCK".equals(String.valueOf(item.get("status")))) {
                return new ApplyOutcome(null, "CONFLICT", "服装单品非在库状态（" + item.get("status") + "），仅在库单品可调价");
            }
            current = PricingPolicyService.dec(product.get("sale_price"));
        }
        if (original == null || current == null || original.compareTo(current) != 0) {
            // 冲突：现价已被人工或其它任务改变 → 旧建议作废，等待重算，绝不覆盖。
            db.update("""
                UPDATE price_adjust_task SET status='CONFLICT', resolution_note=?, updated_at=NOW(3) WHERE id=?
                """, "原价 " + PricingEngine.money(original) + " 与当前价 " + PricingEngine.money(current)
                        + " 不一致，旧建议作废（不覆盖现价），等待重算", taskId);
            return new ApplyOutcome(null, "CONFLICT", "价格已发生变化（原价 " + PricingEngine.money(original)
                    + "，当前价 " + PricingEngine.money(current) + "），旧调价单不覆盖当前价，已作废，请重算后再执行");
        }

        if ("BOOK".equals(type)) {
            // 图书仅更新目标 SKU 并重算商品展示价（取全部 SKU 最低价，与商城列表/详情口径一致）。
            db.update("UPDATE book_sku SET sale_price=?, version=version+1 WHERE sku_id=? AND product_id=?", target, skuId, productId);
            db.update("UPDATE product SET sale_price=(SELECT MIN(sale_price) FROM book_sku WHERE product_id=?) WHERE id=?", productId, productId);
        } else {
            // 服装一物一品：只更新该在库单品的售价（product.sale_price）。
            db.update("UPDATE product SET sale_price=? WHERE id=?", target, productId);
        }

        String trigger = "MANUAL".equals(resolution) || ("REPRICE".equals(resolution)) ? "MANUAL"
                : (Boolean.TRUE.equals(aiFlag(task, "l2.applied")) ? "MODEL" : "RULE");
        String reason = changeReason(task, resolution, target, note);
        db.update("""
            INSERT INTO price_change_log(product_id,sku_id,old_price,new_price,reason,trigger_type,pricing_object,item_code,adjust_task_id,business_date)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """, productId, skuId, current, target, reason, trigger, "BOOK".equals(type) ? "BOOK_SKU" : "CLOTHING_ITEM",
            itemCode, taskId, task.get("business_date"));
        db.update("""
            UPDATE price_adjust_task SET status='APPLIED', applied_price=?, applied_at=NOW(3),
                resolution=COALESCE(?, resolution), resolution_note=COALESCE(?, resolution_note),
                resolved_by=COALESCE(?, resolved_by),
                resolved_at=COALESCE(resolved_at, CASE WHEN ? THEN NOW(3) ELSE NULL END)
            WHERE id=?
            """, target, resolution, note, actorId, resolution != null, taskId);
        evictCache(productId);
        log.info("调价生效：task={} product={} sku={} {} -> {} trigger={} resolution={}",
                task.get("task_no"), productId, skuId, current, target, trigger, resolution);
        BizLogger.priceChange(productId, skuId, PricingEngine.money(current), PricingEngine.money(target),
                trigger, taskId, task.get("task_no") == null ? null : String.valueOf(task.get("task_no")));
        return new ApplyOutcome(detail(taskId), null, null);
    }

    private String changeReason(Map<String, Object> task, String resolution, BigDecimal target, String note) {
        StringBuilder sb = new StringBuilder();
        sb.append("调价单 ").append(task.get("task_no")).append("[").append(task.get("reason_code")).append("]");
        sb.append(" 原价 ").append(PricingEngine.money(PricingPolicyService.dec(task.get("original_price"))));
        sb.append(" → 执行价 ").append(PricingEngine.money(target));
        sb.append("（规则L1 ").append(PricingEngine.money(PricingPolicyService.dec(task.get("l1_price"))));
        if (task.get("l2_price") != null) sb.append("，统计L2 ").append(PricingEngine.money(PricingPolicyService.dec(task.get("l2_price"))));
        sb.append("，建议 ").append(PricingEngine.money(PricingPolicyService.dec(task.get("suggested_price")))).append("）");
        if (Boolean.TRUE.equals(task.get("ai_anomaly"))) sb.append("；AI异常标记：").append(task.get("ai_reason"));
        if (resolution != null) sb.append("；人工处理：").append(resolution).append(note == null || note.isBlank() ? "" : "（" + note + "）");
        return trunc(sb.toString(), 900);
    }

    private boolean aiFlag(Map<String, Object> task, String path) {
        Object raw = task.get("explain_json");
        if (raw == null) return false;
        try {
            var n = Json.mapper.readTree(String.valueOf(raw));
            for (String p : path.split("\\.")) n = n == null ? null : n.get(p);
            return n != null && n.asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    /** 人工直接改价：写价格变更日志（trigger_type=MANUAL），不改动/不删除已有调价单；旧调价单执行时会因原价不符作废。 */
    Map<String, Object> manualPrice(long productId, Long skuId, BigDecimal price, String reason, Long actorId) {
        if (price == null || price.signum() <= 0) throw new BusinessException(ErrorCode.INVALID, "价格必须大于 0");
        if (price.stripTrailingZeros().scale() > 2) throw new BusinessException(ErrorCode.INVALID, "价格最多保留两位小数");
        BigDecimal target = price.setScale(2, RoundingMode.HALF_UP);
        Map<String, Object> p = factorService.productRow(productId);
        String type = String.valueOf(p.get("product_type"));
        Map<String, Object> out = new LinkedHashMap<>();
        tx.executeWithoutResult(s -> {
            BigDecimal current;
            String itemCode = null;
            if ("BOOK".equals(type)) {
                if (skuId == null) throw new BusinessException(ErrorCode.INVALID, "图书改价需指定 skuId");
                Map<String, Object> sku = first("SELECT sale_price FROM book_sku WHERE sku_id=? AND product_id=? FOR UPDATE", skuId, productId);
                if (sku == null) throw new BusinessException(ErrorCode.MISSING, "图书 SKU 不存在");
                current = PricingPolicyService.dec(sku.get("sale_price"));
                db.update("UPDATE book_sku SET sale_price=?, version=version+1 WHERE sku_id=? AND product_id=?", target, skuId, productId);
                db.update("UPDATE product SET sale_price=(SELECT MIN(sale_price) FROM book_sku WHERE product_id=?) WHERE id=?", productId, productId);
            } else {
                Map<String, Object> item = first("SELECT item_code FROM clothing_item WHERE product_id=? FOR UPDATE", productId);
                if (item == null) throw new BusinessException(ErrorCode.MISSING, "服装单品不存在");
                itemCode = String.valueOf(item.get("item_code"));
                Map<String, Object> locked = first("SELECT sale_price FROM product WHERE id=? FOR UPDATE", productId);
                current = PricingPolicyService.dec(locked.get("sale_price"));
                db.update("UPDATE product SET sale_price=? WHERE id=?", target, productId);
            }
            db.update("""
                INSERT INTO price_change_log(product_id,sku_id,old_price,new_price,reason,trigger_type,pricing_object,item_code,adjust_task_id,business_date)
                VALUES(?,?,?,?,?,'MANUAL',?,?,NULL,?)
                """, productId, skuId, current, target,
                "人工改价" + (reason == null || reason.isBlank() ? "" : "：" + reason), "BOOK".equals(type) ? "BOOK_SKU" : "CLOTHING_ITEM",
                itemCode, LocalDate.now());
            out.put("productId", String.valueOf(productId));
            out.put("skuId", skuId == null ? null : String.valueOf(skuId));
            out.put("productType", type);
            out.put("oldPrice", PricingEngine.money(current));
            out.put("newPrice", PricingEngine.money(target));
            out.put("changedBy", actorId == null ? null : String.valueOf(actorId));
            evictCache(productId);
            BizLogger.priceChange(productId, skuId, PricingEngine.money(current), PricingEngine.money(target),
                    "MANUAL", null, "MANUAL_PRICE");
        });
        return out;
    }

    /** 调价生效后由 CacheInvalidator 在事务提交后失效详情/列表/首页/热销缓存（失败持久化并重试）。 */
    private void evictCache(long productId) {
        events.publishEvent(new ProductChangedEvent(productId));
    }

    // ==================== 6. 服装入库一次性出价 ====================

    /** 一物一品服装入库时一次性出价（参考同类历史成交区间 + 品相系数）；同一单品只生成一次 REPRICE 单，滞销后续走每日折价。 */
    Map<String, Object> priceNewClothing(long productId) {
        Map<String, Object> p = factorService.productRow(productId);
        if (!"CLOTHING".equals(String.valueOf(p.get("product_type")))) {
            throw new BusinessException(ErrorCode.INVALID, "仅服装单品支持入库一次性出价");
        }
        Integer existing = db.queryForObject(
            "SELECT COUNT(*) FROM price_adjust_task WHERE product_id=? AND trigger_type='REPRICE'", Integer.class, productId);
        if (existing != null && existing > 0) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("productId", String.valueOf(productId));
            m.put("created", false);
            m.put("note", "该单品已做过入库一次性出价，不重复出价");
            return m;
        }
        LocalDate date = LocalDate.now();
        PricingPolicyService.Policy policy = policyService.load();
        PricingFactorService.PricingObject obj = factorService.load("CLOTHING", productId, null, date, true);
        Evaluation ev = evaluate(obj, policy, false);
        String key = "C:" + productId;
        // 同日每日建议单可能已占用 C:{productId}；一次性出价仅在当日无任务时生成，否则直接复用已有任务。
        Map<String, Object> sameDay = first("SELECT * FROM price_adjust_task WHERE business_date=? AND pricing_key=?", date, key);
        if (sameDay != null) {
            Map<String, Object> out = detail(((Number) sameDay.get("id")).longValue());
            out.put("created", false);
            out.put("note", "当日已存在该单品的建议单，复用之");
            return out;
        }
        String taskNo = "PR" + date.format(DAY) + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        // 入库时商品可能仍为 DRAFT，一次性出价先落为试算/人工单；发布上架后可显式启用（仍走原价一致的乐观校验）。
        tx.executeWithoutResult(s -> db.update("""
            INSERT INTO price_adjust_task(task_no,business_date,pricing_key,trigger_type,product_id,product_type,sku_id,item_code,
                original_price,l1_price,l2_price,suggested_price,status,reason_code,ai_anomaly,ai_reason,explain_json)
            VALUES(?,?,?,'REPRICE',?,'CLOTHING',NULL,?,?,?,?,?,?,?,?,?,?)
            """, taskNo, date, key, productId, obj.itemCode(), obj.currentPrice(), ev.result.l1, ev.result.l2,
            ev.result.suggested, ev.result.manual ? "MANUAL_REVIEW" : "PENDING", ev.result.reasonCode,
            ev.anomaly.anomaly(), trunc(ev.anomaly.reason(), 1000), Json.write(ev.explain)));
        long id = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String, Object> out = detail(id);
        out.put("created", true);
        return out;
    }

    // ==================== 7. 回测（按时间切分：前 60 天训练 / 后 30 天验证，与纯规则比较） ====================

    Map<String, Object> backtest() {
        LocalDate today = LocalDate.now();
        PricingPolicyService.Policy policy = policyService.load();
        LocalDateTime from = today.minusDays(89).atStartOfDay();
        LocalDateTime split = today.minusDays(30).atStartOfDay();
        LocalDateTime to = today.plusDays(1).atStartOfDay();
        List<Map<String, Object>> deals = db.queryForList("""
            SELECT oi.product_id, oi.product_type, oi.sku_id, oi.unit_price, oi.quantity, om.created_at,
                   p.category_id, bp.isbn, COALESCE(bs.grade, ci.grade) AS grade
            FROM order_item oi
            JOIN order_master om ON om.id = oi.order_id
            JOIN product p ON p.id = oi.product_id
            LEFT JOIN book_product bp ON bp.product_id = oi.product_id AND oi.product_type='BOOK'
            LEFT JOIN book_sku bs ON bs.sku_id = oi.sku_id
            LEFT JOIN clothing_item ci ON ci.product_id = oi.product_id AND oi.product_type='CLOTHING'
            LEFT JOIN refund_record rr ON rr.order_id = om.id
            WHERE om.status IN ('PAID','SHIPPED','COMPLETED') AND om.created_at >= ? AND om.created_at < ?
              AND (rr.order_id IS NULL OR rr.status <> 'SUCCESS')
              AND p.product_code NOT LIKE 'TEST%' AND om.order_no NOT LIKE 'TEST%' AND om.request_key NOT LIKE 'TEST%'
            ORDER BY om.created_at, oi.id
            """, from, to);
        Map<String, List<BigDecimal>> train = new HashMap<>();
        List<Map<String, Object>> validation = new ArrayList<>();
        for (var d : deals) {
            Object created = d.get("created_at");
            LocalDateTime t = created instanceof Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime) created;
            BigDecimal price = PricingPolicyService.dec(d.get("unit_price"));
            if (price == null) continue;
            String key = dealKey(d);
            if (t.isBefore(split)) {
                train.computeIfAbsent(key, k -> new ArrayList<>()).add(price);
            } else {
                validation.add(d);
            }
        }
        int covered = 0, coldSamples = 0;
        BigDecimal ruleErrSum = BigDecimal.ZERO, modelErrSum = BigDecimal.ZERO;
        Map<String, BigDecimal> costCache = new HashMap<>();
        for (var d : validation) {
            BigDecimal actual = PricingPolicyService.dec(d.get("unit_price"));
            if (actual == null || actual.signum() <= 0) continue;
            String type = String.valueOf(d.get("product_type"));
            String grade = d.get("grade") == null ? "GOOD" : String.valueOf(d.get("grade"));
            Long skuId = d.get("sku_id") == null ? null : ((Number) d.get("sku_id")).longValue();
            long productId = ((Number) d.get("product_id")).longValue();
            String cacheKey = type + ":" + ("BOOK".equals(type) ? skuId : productId);
            BigDecimal cost;
            if (costCache.containsKey(cacheKey)) {
                cost = costCache.get(cacheKey);
            } else {
                List<Map<String, Object>> rows = "BOOK".equals(type)
                        ? db.queryForList("SELECT qty_remaining,unit_cost,inbound_date FROM price_cost_batch WHERE product_id=? AND sku_id=? AND qty_remaining>0", productId, skuId)
                        : db.queryForList("SELECT qty_remaining,unit_cost,inbound_date FROM price_cost_batch WHERE product_id=? AND sku_id IS NULL AND qty_remaining>0", productId);
                cost = factorService.cost(rows).unitCost();
                costCache.put(cacheKey, cost);
            }
            if (cost == null || cost.signum() <= 0) continue; // 无成本依据的验证样本不计入误差，但计入覆盖率分母
            covered++;
            List<BigDecimal> hist = train.getOrDefault(dealKey(d), List.of());
            PricingEngine.Input in = new PricingEngine.Input(type, grade, actual, cost, null, 1, 0, 0, 0, hist, null);
            PricingEngine.Result res = engine.evaluate(in, policy);
            if (res.l1 == null) continue;
            if (!res.l2Applied) coldSamples++;
            BigDecimal ruleErr = res.l1.subtract(actual).abs().divide(actual, 6, RoundingMode.HALF_UP);
            BigDecimal modelErr = res.deterministic.subtract(actual).abs().divide(actual, 6, RoundingMode.HALF_UP);
            ruleErrSum = ruleErrSum.add(ruleErr);
            modelErrSum = modelErrSum.add(modelErr);
        }
        BigDecimal coverage = validation.isEmpty() ? BigDecimal.ZERO
                : BigDecimal.valueOf(covered).divide(BigDecimal.valueOf(validation.size()), 4, RoundingMode.HALF_UP);
        BigDecimal ruleMape = covered == 0 ? null : ruleErrSum.divide(BigDecimal.valueOf(covered), 4, RoundingMode.HALF_UP);
        BigDecimal modelMape = covered == 0 ? null : modelErrSum.divide(BigDecimal.valueOf(covered), 4, RoundingMode.HALF_UP);
        BigDecimal improvement = (ruleMape == null || modelMape == null) ? null : ruleMape.subtract(modelMape);
        boolean passed = covered > 0 && coverage.compareTo(new BigDecimal("0.5")) >= 0 && modelMape.compareTo(ruleMape) <= 0;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runAt", LocalDateTime.now().withNano(0).toString());
        out.put("windowStart", today.minusDays(89).toString());
        out.put("windowEnd", today.toString());
        out.put("trainDays", 60);
        out.put("validationDays", 30);
        out.put("minSamples", policy.l2MinSamples);
        out.put("deals90d", deals.size());
        out.put("validationSamples", validation.size());
        out.put("coveredSamples", covered);
        out.put("coverage", coverage.toPlainString());
        out.put("coldStartSamples", coldSamples);
        out.put("ruleMape", ruleMape == null ? null : ruleMape.toPlainString());
        out.put("modelMape", modelMape == null ? null : modelMape.toPlainString());
        out.put("improvement", improvement == null ? null : improvement.toPlainString());
        out.put("passed", passed);
        String note;
        if (validation.isEmpty()) note = "近 30 天没有可用的净成交验证样本，无法通过回测";
        else if (covered == 0) note = "验证样本均缺少成本批次，覆盖率 0%，无法通过回测（请先补齐成本批次）";
        else if (coverage.compareTo(new BigDecimal("0.5")) < 0) note = "覆盖率 " + coverage + " 低于 50%，回测不通过";
        else if (modelMape.compareTo(ruleMape) > 0) note = "统计层误差高于纯规则，回测不通过，保持仅试算";
        else note = "回测通过：覆盖率 " + coverage + "，统计加权 MAPE " + modelMape + " ≤ 纯规则 MAPE " + ruleMape + "，可申请开启自动执行";
        out.put("note", note);
        policyService.saveBacktest(out, passed, Json.write(out));
        return out;
    }

    private String dealKey(Map<String, Object> d) {
        String type = String.valueOf(d.get("product_type"));
        String grade = d.get("grade") == null ? "" : String.valueOf(d.get("grade"));
        if ("BOOK".equals(type)) return "B:" + d.get("isbn") + ":" + grade;
        return "C:" + d.get("category_id") + ":" + grade;
    }

    // ==================== 8. 查询 ====================

    Map<String, Object> listOrders(String status, LocalDate businessDate, Long productId, int page, int size) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND t.status=?"); args.add(status); }
        if (businessDate != null) { where.append(" AND t.business_date=?"); args.add(businessDate); }
        if (productId != null) { where.append(" AND t.product_id=?"); args.add(productId); }
        Long total = db.queryForObject("SELECT COUNT(*) FROM price_adjust_task t" + where, Long.class, args.toArray());
        int p = Math.max(1, page), s = Math.min(100, Math.max(1, size));
        List<Object> qargs = new ArrayList<>(args);
        qargs.add(s); qargs.add((p - 1) * s);
        // 深分页优化：延迟关联——先在覆盖索引 (status,id) / 主键上分页取 20 个 id，再回表取整行并关联商品。
        List<Map<String, Object>> rows = db.queryForList("""
            SELECT t.*, p.title AS product_title, p.product_code AS product_code
            FROM (SELECT t.id FROM price_adjust_task t
            """ + where + " ORDER BY t.id DESC LIMIT ? OFFSET ?) k"
                + " JOIN price_adjust_task t ON t.id=k.id JOIN product p ON p.id=t.product_id ORDER BY t.id DESC",
                qargs.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (var r : rows) {
            Map<String, Object> m = taskRow(r);
            m.put("title", r.get("product_title"));
            m.put("productCode", r.get("product_code"));
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total == null ? 0 : total);
        out.put("page", p);
        out.put("size", s);
        return out;
    }

    Map<String, Object> detail(long id) {
        Map<String, Object> r = first("""
            SELECT t.*, p.title AS product_title, p.product_code AS product_code, p.status AS product_status
            FROM price_adjust_task t JOIN product p ON p.id=t.product_id WHERE t.id=?
            """, id);
        if (r == null) throw new BusinessException(ErrorCode.MISSING, "调价单不存在");
        Map<String, Object> out = taskRow(r);
        out.put("title", r.get("product_title"));
        out.put("productCode", r.get("product_code"));
        out.put("productStatus", r.get("product_status"));
        return out;
    }

    private Map<String, Object> taskRow(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("id")));
        m.put("taskId", String.valueOf(r.get("id")));
        m.put("taskNo", r.get("task_no"));
        m.put("businessDate", String.valueOf(r.get("business_date")));
        m.put("pricingKey", r.get("pricing_key"));
        m.put("triggerType", r.get("trigger_type"));
        m.put("productId", String.valueOf(r.get("product_id")));
        m.put("productType", r.get("product_type"));
        m.put("skuId", r.get("sku_id") == null ? null : String.valueOf(r.get("sku_id")));
        m.put("itemCode", r.get("item_code"));
        m.put("originalPrice", PricingEngine.money(PricingPolicyService.dec(r.get("original_price"))));
        m.put("l1Price", PricingEngine.money(PricingPolicyService.dec(r.get("l1_price"))));
        m.put("l2Price", PricingEngine.money(PricingPolicyService.dec(r.get("l2_price"))));
        m.put("suggestedPrice", PricingEngine.money(PricingPolicyService.dec(r.get("suggested_price"))));
        m.put("appliedPrice", PricingEngine.money(PricingPolicyService.dec(r.get("applied_price"))));
        m.put("status", r.get("status"));
        m.put("reasonCode", r.get("reason_code"));
        m.put("aiAnomaly", PricingPolicyService.bool(r.get("ai_anomaly")));
        m.put("aiReason", r.get("ai_reason"));
        m.put("resolution", r.get("resolution"));
        m.put("resolutionNote", r.get("resolution_note"));
        m.put("resolvedBy", r.get("resolved_by") == null ? null : String.valueOf(r.get("resolved_by")));
        m.put("resolvedAt", r.get("resolved_at") == null ? null : String.valueOf(r.get("resolved_at")));
        m.put("appliedAt", r.get("applied_at") == null ? null : String.valueOf(r.get("applied_at")));
        m.put("createdAt", String.valueOf(r.get("created_at")));
        m.put("updatedAt", String.valueOf(r.get("updated_at")));
        Object raw = r.get("explain_json");
        if (raw != null) {
            try {
                m.put("explain", Json.mapper.readValue(String.valueOf(raw),
                        Json.mapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class)));
            } catch (Exception ignored) {
                m.put("explain", null);
            }
        }
        return m;
    }

    /** 价格历史曲线（SKU / 单品维度）：按价格变更日志时间升序返回。 */
    Map<String, Object> history(Long productId, Long skuId, int limit) {
        if (productId == null) throw new BusinessException(ErrorCode.INVALID, "缺少 productId");
        Map<String, Object> product = factorService.productRow(productId);
        String type = String.valueOf(product.get("product_type"));
        StringBuilder sql = new StringBuilder("""
            SELECT id,product_id,sku_id,item_code,old_price,new_price,reason,trigger_type,adjust_task_id,business_date,created_at
            FROM price_change_log WHERE product_id=?
            """);
        List<Object> args = new ArrayList<>();
        args.add(productId);
        if (skuId != null) { sql.append(" AND sku_id=?"); args.add(skuId); }
        else if ("CLOTHING".equals(type)) { sql.append(" AND sku_id IS NULL"); }
        // 深分页/大历史优化：走 (product_id, sku_id, created_at) 索引倒序取最近 limit 条，再在内存反转为时间升序。
        List<Map<String, Object>> rows;
        if (limit > 0) {
            sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
            args.add(limit);
            rows = new ArrayList<>(db.queryForList(sql.toString(), args.toArray()));
            Collections.reverse(rows);
        } else {
            sql.append(" ORDER BY created_at ASC, id ASC");
            rows = db.queryForList(sql.toString(), args.toArray());
        }
        List<Map<String, Object>> points = new ArrayList<>();
        for (var r : rows) {
            BigDecimal oldP = PricingPolicyService.dec(r.get("old_price"));
            BigDecimal newP = PricingPolicyService.dec(r.get("new_price"));
            BigDecimal rate = (oldP != null && oldP.signum() > 0 && newP != null)
                    ? newP.subtract(oldP).divide(oldP, 4, RoundingMode.HALF_UP) : null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("logId", String.valueOf(r.get("id")));
            m.put("time", String.valueOf(r.get("created_at")));
            m.put("businessDate", String.valueOf(r.get("business_date")));
            m.put("oldPrice", PricingEngine.money(oldP));
            m.put("newPrice", PricingEngine.money(newP));
            m.put("changeRate", rate == null ? null : rate.toPlainString());
            m.put("triggerType", r.get("trigger_type"));
            m.put("reason", r.get("reason"));
            m.put("adjustTaskId", r.get("adjust_task_id") == null ? null : String.valueOf(r.get("adjust_task_id")));
            m.put("itemCode", r.get("item_code"));
            points.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("productType", type);
        out.put("title", product.get("title"));
        out.put("skuId", skuId == null ? null : String.valueOf(skuId));
        out.put("salePrice", PricingEngine.money(PricingPolicyService.dec(product.get("sale_price"))));
        if ("BOOK".equals(type) && skuId != null) {
            var sku = first("SELECT sku_id,grade,sale_price FROM book_sku WHERE sku_id=? AND product_id=?", skuId, productId);
            if (sku != null) {
                out.put("grade", sku.get("grade"));
                out.put("currentPrice", PricingEngine.money(PricingPolicyService.dec(sku.get("sale_price"))));
            }
        } else {
            out.put("currentPrice", out.get("salePrice"));
            var item = first("SELECT item_code,grade FROM clothing_item WHERE product_id=?", productId);
            if (item != null) { out.put("grade", item.get("grade")); out.put("itemCode", item.get("item_code")); }
        }
        out.put("points", points);
        return out;
    }

    // ==================== 工具 ====================

    private Map<String, Object> first(String sql, Object... args) {
        List<Map<String, Object>> rows = db.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String pricingKey(String type, long productId, Long skuId) {
        return "BOOK".equals(type) ? "B:" + skuId : "C:" + productId;
    }

    private static String trunc(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
