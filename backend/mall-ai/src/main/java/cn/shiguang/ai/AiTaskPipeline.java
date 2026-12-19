package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 通用 AI 任务管线框架（aiTaskPipeline）。
 *
 * 状态机：PENDING → PROCESSING → SUCCESS / FAILED / REVIEW（REVIEW 经人工修正后续跑转 SUCCESS）。
 * - 任务持久化在 ai_task，唯一键 (task_type, source_key, input_version)。
 * - 有界线程池 + 信号量按租约领取：UPDATE ... WHERE status='PENDING' AND version=? 抢占；
 *   每次写回都带 version + lease_owner 条件，旧执行者无法覆盖新结果。
 * - 失败自动重试（retry_count 记录已用尝试次数，达上限转 FAILED 终态）；定时回收过期租约。
 * - 每步执行明细写入 steps_json，可断点查看；REVIEW 断点保存 nextStepIndex，人工修正后从断点续跑。
 */
@Service
class AiTaskPipeline {
    private static final Logger log = LoggerFactory.getLogger(AiTaskPipeline.class);

    private final JdbcTemplate db;
    private final LlmClient llm;
    private final OcrClient ocrClient;
    private final PipelineRegistry registry;
    private final String owner;
    private final int maxAttempts;
    private final int leaseSeconds;
    private final int maxCalls;
    private final BigDecimal maxCost;
    private final BigDecimal callCostEstimate;
    private final int workers;
    private final boolean enabled;
    private final Semaphore permits;
    private final ThreadPoolExecutor executor;

    AiTaskPipeline(JdbcTemplate db, LlmClient llm, OcrClient ocrClient, PipelineRegistry registry,
                   @Value("${ai.pipeline.max-attempts:2}") int maxAttempts,
                   @Value("${ai.pipeline.lease-seconds:60}") int leaseSeconds,
                   @Value("${ai.pipeline.max-calls:8}") int maxCalls,
                   @Value("${ai.pipeline.max-cost:2.00}") BigDecimal maxCost,
                   @Value("${ai.pipeline.call-cost-estimate:0.02}") BigDecimal callCostEstimate,
                   @Value("${ai.pipeline.workers:2}") int workers,
                   @Value("${ai.pipeline.queue-capacity:8}") int queueCapacity,
                   @Value("${ai.pipeline.enabled:true}") boolean enabled,
                   @Value("${ai.mock:false}") boolean mock) {
        this.db = db;
        this.llm = llm;
        this.ocrClient = ocrClient;
        this.registry = registry;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.leaseSeconds = Math.max(5, leaseSeconds);
        this.maxCalls = Math.max(1, maxCalls);
        this.maxCost = maxCost;
        this.callCostEstimate = callCostEstimate;
        this.workers = Math.max(1, workers);
        this.enabled = enabled;
        this.mock = mock;
        this.owner = "worker-" + ProcessHandle.current().pid() + "-" + UUID.randomUUID().toString().substring(0, 8);
        this.permits = new Semaphore(this.workers);
        this.executor = new ThreadPoolExecutor(this.workers, this.workers, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)),
                r -> {
                    Thread t = new Thread(r, "ai-pipeline-" + (System.nanoTime() % 1000));
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    private final boolean mock;

    // ---------- 对外：创建 / 查询 ----------

    @Transactional
    Map<String, Object> create(String taskType, String sourceKey, Integer inputVersion, JsonNode input) {
        if (taskType == null || !registry.supports(taskType)) {
            throw new BusinessException(ErrorCode.INVALID, "不支持的任务类型：" + taskType);
        }
        if (input == null || !input.isObject()) throw new BusinessException(ErrorCode.INVALID, "input 必须为 JSON 对象");
        // 商品识别管线必须带图片；内容生成任务以商品事实数据为输入，不强制图片。
        if (!PipelineTypes.CONTENT.equals(taskType) && !ctxHasImages(input)) {
            throw new BusinessException(ErrorCode.INVALID, "imageUrls 不能为空");
        }
        String key = sourceKey == null || sourceKey.isBlank() ? "AUTO-" + UUID.randomUUID() : sourceKey.trim();
        if (key.length() > 120) throw new BusinessException(ErrorCode.INVALID, "sourceKey 过长");
        int version;
        if (inputVersion == null) {
            Integer max = db.queryForObject(
                "SELECT COALESCE(MAX(input_version),0) FROM ai_task WHERE task_type=? AND source_key=?",
                Integer.class, taskType, key);
            version = (max == null ? 0 : max) + 1;
        } else {
            if (inputVersion < 1) throw new BusinessException(ErrorCode.INVALID, "inputVersion 必须 >= 1");
            version = inputVersion;
        }
        String inputJson = Json.write(input);
        try {
            db.update("""
                INSERT INTO ai_task(task_type,source_key,input_version,input_json,status,retry_count)
                VALUES(?,?,?,?,'PENDING',0)
                """, taskType, key, version, inputJson);
        } catch (DuplicateKeyException dup) {
            // 同来源明细 + 类型 + 输入版本幂等：直接返回既有任务。
            var exists = db.queryForList(
                "SELECT id FROM ai_task WHERE task_type=? AND source_key=? AND input_version=?", taskType, key, version);
            if (exists.isEmpty()) throw dup;
            return detail(((Number) exists.get(0).get("id")).longValue());
        }
        Long id = db.queryForObject(
            "SELECT id FROM ai_task WHERE task_type=? AND source_key=? AND input_version=?", Long.class, taskType, key, version);
        return detail(id == null ? 0 : id);
    }

    private boolean ctxHasImages(JsonNode input) {
        JsonNode arr = input.get("imageUrls");
        if (arr == null || !arr.isArray() || arr.isEmpty()) return false;
        for (JsonNode n : arr) if (n == null || n.isNull() || n.asText().isBlank()) return false;
        return true;
    }

    Map<String, Object> detail(long taskId) {
        var rows = db.queryForList("""
            SELECT id,task_type,source_key,input_version,input_json,output_json,steps_json,status,retry_count,
                   version,lease_owner,lease_until,error_message,started_at,finished_at,created_at,updated_at
            FROM ai_task WHERE id=?
            """, taskId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        return toMap(rows.get(0));
    }

    List<Map<String, Object>> list(String status, String taskType, int page, int size) {
        StringBuilder sql = new StringBuilder("""
            SELECT id,task_type,source_key,input_version,input_json,output_json,steps_json,status,retry_count,
                   version,lease_owner,lease_until,error_message,started_at,finished_at,created_at,updated_at
            FROM ai_task
            """);
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { sql.append(" WHERE status=?"); args.add(status.trim().toUpperCase()); }
        if (taskType != null && !taskType.isBlank()) {
            sql.append(args.isEmpty() ? " WHERE " : " AND ").append("task_type=?");
            args.add(taskType.trim());
        }
        sql.append(" ORDER BY id DESC LIMIT ? OFFSET ?");
        args.add(size); args.add((page - 1) * size);
        return db.queryForList(sql.toString(), args.toArray()).stream().map(this::toMap).toList();
    }

    private Map<String, Object> toMap(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskId", String.valueOf(r.get("id")));
        out.put("taskType", r.get("task_type"));
        out.put("sourceKey", r.get("source_key"));
        out.put("inputVersion", r.get("input_version"));
        out.put("status", r.get("status"));
        out.put("retryCount", r.get("retry_count"));
        out.put("version", r.get("version"));
        out.put("errorMessage", r.get("error_message"));
        out.put("startedAt", r.get("started_at") == null ? null : String.valueOf(r.get("started_at")));
        out.put("finishedAt", r.get("finished_at") == null ? null : String.valueOf(r.get("finished_at")));
        out.put("createdAt", String.valueOf(r.get("created_at")));
        out.put("updatedAt", String.valueOf(r.get("updated_at")));
        out.put("input", Json.read(r.get("input_json") == null ? null : String.valueOf(r.get("input_json"))));
        JsonNode output = Json.read(r.get("output_json") == null ? null : String.valueOf(r.get("output_json")));
        out.put("output", output);
        JsonNode steps = Json.read(r.get("steps_json") == null ? null : String.valueOf(r.get("steps_json")));
        out.put("steps", steps == null || !steps.isArray() ? Json.mapper.createArrayNode() : steps);
        boolean pendingReview = db.queryForObject(
            "SELECT COUNT(*) FROM ai_review_task WHERE task_id=? AND result IS NULL", Integer.class, r.get("id")) > 0;
        out.put("pendingReview", pendingReview);
        return out;
    }

    /** 手动重跑：终态（FAILED/REVIEW/SUCCESS）才允许；新建输入版本，复用同一来源业务对象。 */
    Map<String, Object> rerun(long taskId) {
        var rows = db.queryForList("SELECT task_type,source_key,status,input_json FROM ai_task WHERE id=?", taskId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var r = rows.get(0);
        String status = String.valueOf(r.get("status"));
        if (!("FAILED".equals(status) || "REVIEW".equals(status) || "SUCCESS".equals(status))) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务尚未结束，不能重跑");
        }
        return create(String.valueOf(r.get("task_type")), String.valueOf(r.get("source_key")), null,
                Json.read(String.valueOf(r.get("input_json"))));
    }

    // ---------- 调度：领取 / 执行 ----------

    @Scheduled(fixedDelayString = "${ai.pipeline.dispatch-ms:400}")
    void dispatch() {
        if (!enabled) return;
        while (permits.tryAcquire()) {
            Long taskId = claimNext();
            if (taskId == null) { permits.release(); break; }
            try {
                executor.execute(() -> {
                    try {
                        runClaimed(taskId);
                    } catch (Throwable t) {
                        log.warn("AI 管线任务 {} 执行异常", taskId, t);
                    } finally {
                        permits.release();
                    }
                });
            } catch (RejectedExecutionException rejected) {
                permits.release();
                db.update("""
                    UPDATE ai_task SET status='PENDING', lease_owner=NULL, lease_until=NULL,
                           retry_count=GREATEST(retry_count-1,0), version=version+1
                    WHERE id=? AND status='PROCESSING' AND lease_owner=?
                    """, taskId, owner);
                break;
            }
        }
    }

    private Long claimNext() {
        for (var row : db.queryForList("SELECT id,version FROM ai_task WHERE status='PENDING' AND lease_until IS NULL ORDER BY id LIMIT 8")) {
            long id = ((Number) row.get("id")).longValue();
            int version = ((Number) row.get("version")).intValue();
            int n = db.update("""
                UPDATE ai_task SET status='PROCESSING', lease_owner=?,
                       lease_until=DATE_ADD(NOW(3), INTERVAL ? SECOND),
                       retry_count=retry_count+1, version=version+1,
                       started_at=COALESCE(started_at,NOW(3)), error_message=NULL, updated_at=NOW(3)
                WHERE id=? AND status='PENDING' AND version=?
                """, owner, leaseSeconds, id, version);
            if (n == 1) return id;
        }
        return null;
    }

    /** 过期租约回收：未达尝试上限重新入队，否则转 FAILED 终态。版本条件防止与旧执行者竞争。 */
    @Scheduled(fixedDelayString = "${ai.pipeline.lease-scan-ms:5000}")
    void reclaimExpired() {
        if (!enabled) return;
        var expired = db.queryForList(
            "SELECT id,version,retry_count FROM ai_task WHERE status='PROCESSING' AND lease_until < NOW(3)");
        for (var row : expired) {
            long id = ((Number) row.get("id")).longValue();
            int version = ((Number) row.get("version")).intValue();
            int attempts = ((Number) row.get("retry_count")).intValue();
            if (attempts < maxAttempts) {
                db.update("""
                    UPDATE ai_task SET status='PENDING', lease_owner=NULL, lease_until=NULL,
                           error_message='执行租约过期，重新入队', version=version+1, updated_at=NOW(3)
                    WHERE id=? AND version=? AND status='PROCESSING'
                    """, id, version);
            } else {
                db.update("""
                    UPDATE ai_task SET status='FAILED', lease_owner=NULL, lease_until=NULL,
                           error_message='执行租约过期且尝试次数已用尽', version=version+1,
                           finished_at=NOW(3), updated_at=NOW(3)
                    WHERE id=? AND version=? AND status='PROCESSING'
                    """, id, version);
            }
        }
    }

    private void runClaimed(long taskId) {
        var rows = db.queryForList("""
            SELECT id,task_type,source_key,input_version,input_json,output_json,steps_json,status,retry_count,version,lease_owner
            FROM ai_task WHERE id=?
            """, taskId);
        if (rows.isEmpty()) return;
        var row = rows.get(0);
        if (!"PROCESSING".equals(String.valueOf(row.get("status"))) || !owner.equals(String.valueOf(row.get("lease_owner")))) return;

        String taskType = String.valueOf(row.get("task_type"));
        String sourceKey = String.valueOf(row.get("source_key"));
        int inputVersion = ((Number) row.get("input_version")).intValue();
        int attempt = ((Number) row.get("retry_count")).intValue();
        int version = ((Number) row.get("version")).intValue();
        ObjectNode input = asObject(Json.read(String.valueOf(row.get("input_json"))));
        ObjectNode output = asObject(Json.read(row.get("output_json") == null ? null : String.valueOf(row.get("output_json"))));
        ObjectNode state = output.has("state") && output.get("state").isObject()
                ? (ObjectNode) output.get("state") : Json.mapper.createObjectNode();
        ArrayNode steps = asArray(Json.read(row.get("steps_json") == null ? null : String.valueOf(row.get("steps_json"))));
        int nextStepIndex = output.path("nextStepIndex").asInt(0);
        List<PipelineStep> chain = registry.chain(taskType);

        PipelineContext ctx = new PipelineContext(taskId, taskType, sourceKey, inputVersion, attempt,
                input, state, steps, nextStepIndex, llm, ocrClient, maxCalls, maxCost, callCostEstimate, mock);
        AiTaskContext.set(taskId);
        try {
            for (int i = nextStepIndex; i < chain.size(); i++) {
                PipelineStep step = chain.get(i);
                long start = System.currentTimeMillis();
                try {
                    step.execute(ctx);
                    ctx.nextStepIndex = i + 1;
                    recordStep(ctx, step, "OK", System.currentTimeMillis() - start, null);
                    version = persistProgress(ctx, version);
                } catch (ReviewException re) {
                    ctx.nextStepIndex = i;
                    ctx.putState("reviewReason", re.reason());
                    ctx.putState("reviewMessage", re.getMessage() == null ? re.reason() : re.getMessage());
                    ctx.putState("reviewData", re.data());
                    recordStep(ctx, step, "REVIEW", System.currentTimeMillis() - start,
                            Map.of("reason", re.reason(), "message", String.valueOf(re.getMessage())));
                    persistReview(ctx, version);
                    return;
                } catch (LeaseLostException lost) {
                    log.warn("AI 任务 {} 租约丢失，放弃写回", taskId);
                    return;
                } catch (Exception e) {
                    String msg = errMsg(e);
                    ctx.putState("lastError", msg);
                    recordStep(ctx, step, "FAILED", System.currentTimeMillis() - start,
                            Map.of("error", msg, "attempt", attempt));
                    handleFailure(ctx, version, msg);
                    return;
                }
            }
            finishSuccess(ctx, version);
        } finally {
            AiTaskContext.clear();
        }
    }

    // ---------- 持久化（全部带 version + lease_owner 条件） ----------

    private int persistProgress(PipelineContext ctx, int version) {
        int n = db.update("""
            UPDATE ai_task SET output_json=?, steps_json=?, version=version+1,
                   lease_until=DATE_ADD(NOW(3), INTERVAL ? SECOND), updated_at=NOW(3)
            WHERE id=? AND version=? AND lease_owner=? AND status='PROCESSING'
            """, Json.write(buildOutput(ctx)), Json.write(ctx.steps), leaseSeconds,
                ctx.taskId, version, owner);
        if (n != 1) throw new LeaseLostException();
        return version + 1;
    }

    private void persistReview(PipelineContext ctx, int version) {
        int n = db.update("""
            UPDATE ai_task SET status='REVIEW', output_json=?, steps_json=?, error_message=NULL,
                   lease_owner=NULL, lease_until=NULL, finished_at=NOW(3), version=version+1, updated_at=NOW(3)
            WHERE id=? AND version=? AND lease_owner=? AND status='PROCESSING'
            """, Json.write(buildOutput(ctx)), Json.write(ctx.steps), ctx.taskId, version, owner);
        if (n != 1) return; // 租约丢失：旧执行者不写 REVIEW
        db.update("INSERT INTO ai_review_task(task_id) VALUES(?)", ctx.taskId);
    }

    private void handleFailure(PipelineContext ctx, int version, String message) {
        String msg = message.length() > 480 ? message.substring(0, 480) : message;
        if (ctx.attempt < maxAttempts) {
            // 自动重试：回到 PENDING 等待下一次领取，断点（nextStepIndex/steps）保留供排查。
            int n = db.update("""
                UPDATE ai_task SET status='PENDING', output_json=?, steps_json=?, error_message=?,
                       lease_owner=NULL, lease_until=NULL, finished_at=NULL, version=version+1, updated_at=NOW(3)
                WHERE id=? AND version=? AND lease_owner=? AND status='PROCESSING'
                """, Json.write(buildOutput(ctx)), Json.write(ctx.steps), msg, ctx.taskId, version, owner);
            if (n == 1) log.info("AI 任务 {} 第 {} 次执行失败，已重新入队：{}", ctx.taskId, ctx.attempt, msg);
        } else {
            db.update("""
                UPDATE ai_task SET status='FAILED', output_json=?, steps_json=?, error_message=?,
                       lease_owner=NULL, lease_until=NULL, finished_at=NOW(3), version=version+1, updated_at=NOW(3)
                WHERE id=? AND version=? AND lease_owner=? AND status='PROCESSING'
                """, Json.write(buildOutput(ctx)), Json.write(ctx.steps), msg, ctx.taskId, version, owner);
        }
    }

    private void finishSuccess(PipelineContext ctx, int version) {
        db.update("""
            UPDATE ai_task SET status='SUCCESS', output_json=?, steps_json=?, error_message=NULL,
                   lease_owner=NULL, lease_until=NULL, finished_at=NOW(3), version=version+1, updated_at=NOW(3)
            WHERE id=? AND version=? AND lease_owner=? AND status='PROCESSING'
            """, Json.write(buildOutput(ctx)), Json.write(ctx.steps), ctx.taskId, version, owner);
    }

    private ObjectNode buildOutput(PipelineContext ctx) {
        ObjectNode out = Json.mapper.createObjectNode();
        out.set("state", ctx.state);
        out.put("nextStepIndex", ctx.nextStepIndex);
        for (String k : List.of("result", "reviewReason", "reviewMessage", "reviewData", "lowConfidenceFields")) {
            if (ctx.state.has(k)) out.set(k, ctx.state.get(k));
        }
        return out;
    }

    private void recordStep(PipelineContext ctx, PipelineStep step, String status, long durationMs, Map<String, Object> detail) {
        ObjectNode rec = ctx.steps.addObject();
        rec.put("order", step.order());
        rec.put("step", step.name());
        rec.put("status", status);
        rec.put("attempt", ctx.attempt);
        rec.put("durationMs", Math.max(1, durationMs));
        if (detail != null) rec.set("detail", Json.valueToTree(detail));
    }

    // ---------- 人工 REVIEW ----------

    @Transactional
    Map<String, Object> resolve(long taskId, String result, Map<String, Object> correctedData, long reviewerId) {
        String r = result == null ? "" : result.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PASS", "MODIFY", "REJECT").contains(r)) {
            throw new BusinessException(ErrorCode.INVALID, "result 只允许 PASS/MODIFY/REJECT");
        }
        var rows = db.queryForList("SELECT id,status,output_json,version FROM ai_task WHERE id=?", taskId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var row = rows.get(0);
        String status = String.valueOf(row.get("status"));
        var pending = db.queryForList(
            "SELECT id,review_type FROM ai_review_task WHERE task_id=? AND result IS NULL AND invalidated=FALSE ORDER BY id DESC LIMIT 1", taskId);
        if (pending.isEmpty()) throw new BusinessException(ErrorCode.CONFLICT, "任务没有待人工确认的记录");
        if (!"PIPELINE".equals(String.valueOf(pending.get(0).get("review_type")))) {
            throw new BusinessException(ErrorCode.CONFLICT, "内容审核请使用审核工作台接口 /api/admin/ai/review/{id}/decide");
        }
        long reviewId = ((Number) pending.get(0).get("id")).longValue();
        String correctedJson = correctedData == null || correctedData.isEmpty() ? null : Json.write(correctedData);

        if ("REVIEW".equals(status)) {
            db.update("UPDATE ai_review_task SET result=?, corrected_data=?, reviewer_id=? WHERE id=?",
                    r, correctedJson, reviewerId, reviewId);
            if ("REJECT".equals(r)) {
                db.update("""
                    UPDATE ai_task SET status='FAILED', finished_at=NOW(3), error_message='人工审核驳回',
                           lease_owner=NULL, lease_until=NULL, version=version+1, updated_at=NOW(3)
                    WHERE id=? AND status='REVIEW' AND version=?
                    """, taskId, row.get("version"));
                return detail(taskId);
            }
            // PASS/MODIFY：合并人工修正值，清空断点原因，重新入队从 nextStepIndex 续跑。
            ObjectNode output = asObject(Json.read(row.get("output_json") == null ? null : String.valueOf(row.get("output_json"))));
            ObjectNode state = output.has("state") && output.get("state").isObject()
                    ? (ObjectNode) output.get("state") : output.putObject("state");
            ObjectNode corr = state.has("corrected") && state.get("corrected").isObject()
                    ? (ObjectNode) state.get("corrected") : state.putObject("corrected");
            if (correctedData != null) {
                for (var e : correctedData.entrySet()) {
                    if (e.getValue() == null) continue;
                    corr.put(e.getKey(), String.valueOf(e.getValue()));
                }
            }
            state.remove(List.of("reviewReason", "reviewMessage", "reviewData"));
            output.set("state", state);
            if (!output.has("nextStepIndex")) output.put("nextStepIndex", 0);
            int n = db.update("""
                UPDATE ai_task SET status='PENDING', retry_count=0, lease_owner=NULL, lease_until=NULL,
                       error_message=NULL, finished_at=NULL, output_json=?, version=version+1, updated_at=NOW(3)
                WHERE id=? AND status='REVIEW' AND version=?
                """, Json.write(output), taskId, row.get("version"));
            if (n != 1) throw new BusinessException(ErrorCode.CONFLICT, "任务状态已变化，请刷新");
            return detail(taskId);
        }

        if ("SUCCESS".equals(status)) {
            // 已上架商品待审修订：管理员确认/修正后落到商品主档。
            if (correctedData != null && !correctedData.isEmpty()) applyRevision(row, correctedData);
            db.update("UPDATE ai_review_task SET result=?, corrected_data=?, reviewer_id=? WHERE id=?",
                    r, correctedJson, reviewerId, reviewId);
            return detail(taskId);
        }
        throw new BusinessException(ErrorCode.CONFLICT, "当前状态不支持人工审核");
    }

    private void applyRevision(Map<String, Object> taskRow, Map<String, Object> corrected) {
        ObjectNode output = asObject(Json.read(taskRow.get("output_json") == null ? null : String.valueOf(taskRow.get("output_json"))));
        String productId = output.path("result").path("productId").asText(null);
        if (productId == null || productId.isBlank()) return;
        long pid = Long.parseLong(productId);
        if (corrected.get("title") != null && !String.valueOf(corrected.get("title")).isBlank()) {
            db.update("UPDATE product SET title=? WHERE id=?", String.valueOf(corrected.get("title")).trim(), pid);
        }
        if (corrected.get("categoryId") != null) {
            long cid;
            try { cid = Long.parseLong(String.valueOf(corrected.get("categoryId"))); }
            catch (NumberFormatException e) { throw new BusinessException(ErrorCode.INVALID, "categoryId 非法"); }
            Integer exists = db.queryForObject("SELECT COUNT(*) FROM category WHERE id=?", Integer.class, cid);
            if (exists == null || exists == 0) throw new BusinessException(ErrorCode.INVALID, "分类不存在");
            db.update("UPDATE product SET category_id=? WHERE id=?", cid, pid);
        }
    }

    List<Map<String, Object>> pendingReviews() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : db.queryForList("""
                SELECT r.id AS review_id, r.created_at AS review_created_at, t.id AS task_id, t.task_type, t.source_key,
                       t.input_version, t.status AS task_status, t.input_json, t.output_json, t.error_message
                FROM ai_review_task r JOIN ai_task t ON t.id=r.task_id
                WHERE r.result IS NULL AND r.invalidated=FALSE AND r.review_type='PIPELINE' ORDER BY r.id DESC
                """)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reviewId", String.valueOf(r.get("review_id")));
            m.put("taskId", String.valueOf(r.get("task_id")));
            m.put("taskType", r.get("task_type"));
            m.put("sourceKey", r.get("source_key"));
            m.put("inputVersion", r.get("input_version"));
            m.put("taskStatus", r.get("task_status"));
            m.put("reviewCreatedAt", String.valueOf(r.get("review_created_at")));
            JsonNode output = Json.read(r.get("output_json") == null ? null : String.valueOf(r.get("output_json")));
            JsonNode state = output == null ? null : output.get("state");
            m.put("reviewReason", state == null ? null : state.path("reviewReason").asText(null));
            m.put("reviewMessage", state == null ? null : state.path("reviewMessage").asText(null));
            m.put("lowConfidenceFields", state == null ? null : state.get("lowConfidenceFields"));
            m.put("input", Json.read(r.get("input_json") == null ? null : String.valueOf(r.get("input_json"))));
            m.put("output", output);
            out.add(m);
        }
        return out;
    }

    // ---------- Mock OCR 规则（仅测试/联调） ----------

    void upsertMockOcrRule(String imageUrl, List<String> barcodes, List<String> texts, Integer failTimes) {
        if (imageUrl == null || imageUrl.isBlank()) throw new BusinessException(ErrorCode.INVALID, "imageUrl 不能为空");
        int fails = failTimes == null ? 0 : Math.max(0, failTimes);
        try {
            db.update("""
                INSERT INTO ai_mock_ocr_rule(image_url,barcodes,texts,fail_times) VALUES(?,?,?,?)
                ON DUPLICATE KEY UPDATE barcodes=VALUES(barcodes), texts=VALUES(texts), fail_times=VALUES(fail_times)
                """, imageUrl.trim(), Json.write(barcodes == null ? List.of() : barcodes),
                Json.write(texts == null ? List.of() : texts), fails);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INTERNAL, "保存 mock OCR 规则失败");
        }
    }

    // ---------- 工具 ----------

    private static ObjectNode asObject(JsonNode n) {
        return n != null && n.isObject() ? (ObjectNode) n : Json.mapper.createObjectNode();
    }

    private static ArrayNode asArray(JsonNode n) {
        return n != null && n.isArray() ? (ArrayNode) n : Json.mapper.createArrayNode();
    }

    private static String errMsg(Throwable e) {
        String m = e.getMessage();
        return (m == null || m.isBlank()) ? e.getClass().getSimpleName() : m;
    }
}
