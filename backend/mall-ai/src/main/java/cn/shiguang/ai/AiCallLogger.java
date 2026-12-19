package cn.shiguang.ai;

import cn.shiguang.common.BizLogger;
import java.math.BigDecimal;
import java.util.concurrent.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** AI 调用日志异步落库：线程池 + 有界队列，落库失败仅告警，不影响主流程。 */
@Component
class AiCallLogger {
    record Entry(String scene, String provider, String model, Integer promptTokens, Integer completionTokens,
                 BigDecimal cost, String currency, int durationMs, boolean success, String errorMessage, boolean mock) {}

    private static final Logger log = LoggerFactory.getLogger(AiCallLogger.class);
    private final JdbcTemplate db;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(1000),
            r -> { Thread t = new Thread(r, "ai-call-log"); t.setDaemon(true); return t; },
            new ThreadPoolExecutor.DiscardPolicy());

    AiCallLogger(JdbcTemplate db) { this.db = db; }

    void log(Entry e) {
        // 在调用线程捕获任务号与模板版本：落库线程不继承 ThreadLocal。
        Long taskId = AiTaskContext.taskId();
        String templateVersion = AiTaskContext.templateVersion();
        // 结构化业务事件（携带当前请求 traceId），与落库异步线程解耦。
        try {
            BizLogger.aiCall(e.scene(), e.provider(), e.model(), e.success(),
                    e.cost() == null ? null : e.cost().toPlainString(), e.currency(),
                    e.promptTokens(), e.completionTokens(), e.durationMs(), e.mock(), taskId, templateVersion);
        } catch (Exception ignored) {
            // 审计事件失败不影响调用主流程
        }
        try {
            pool.execute(() -> {
                try {
                    db.update("""
                        INSERT INTO ai_call_log(task_id,scene,provider,model,prompt_tokens,completion_tokens,cost,currency,duration_ms,success,error_message,mock,prompt_version)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """, taskId, e.scene(), e.provider(), e.model(), e.promptTokens(), e.completionTokens(),
                        e.cost(), e.currency(), e.durationMs(), e.success(), e.errorMessage(), e.mock(), templateVersion);
                } catch (Exception ex) {
                    log.warn("AI 调用日志落库失败（不影响主流程）", ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn("AI 调用日志队列已满，丢弃一条记录");
        }
    }
}
