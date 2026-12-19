package cn.shiguang.trade;

import cn.shiguang.common.JobLock;
import java.time.Duration;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 退款结果补偿：每分钟扫描处理中/受理中的退款单，向渠道查询最终结果，兜底退款回调丢失。
 * 多实例部署通过数据库租约锁互斥（60s）；单条记录的处理本身幂等（状态条件更新）。
 */
@Component
class RefundCompensationJob {
    private static final Logger log = LoggerFactory.getLogger(RefundCompensationJob.class);
    private static final String JOB = "refund-compensation";
    private static final Duration LEASE = Duration.ofSeconds(60);

    private final RefundService refundService;
    private final JobLock jobLock;
    private final JdbcTemplate db;

    RefundCompensationJob(RefundService refundService, JobLock jobLock, JdbcTemplate db) {
        this.refundService = refundService;
        this.jobLock = jobLock;
        this.db = db;
    }

    @Scheduled(fixedDelay = 60_000)
    void run() {
        boolean locked;
        try {
            locked = jobLock.tryLock(JOB, LEASE);
        } catch (Exception e) {
            log.warn("退款补偿任务获取互斥锁失败，本轮跳过：{}", e.getMessage());
            return;
        }
        if (!locked) return;
        try {
            int done = compensatePending();
            if (done > 0) log.info("退款补偿完成：本次推进 {} 笔", done);
        } catch (Exception e) {
            log.warn("退款补偿任务执行失败：{}", e.getMessage());
        } finally {
            try {
                jobLock.unlock(JOB);
            } catch (Exception e) {
                log.warn("退款补偿任务释放互斥锁失败（租约到期后自动释放）：{}", e.getMessage());
            }
        }
    }

    int compensatePending() {
        var rows = db.queryForList("""
            SELECT order_id,refund_no FROM refund_record WHERE status IN ('REQUESTED','PROCESSING')
              AND (next_check IS NULL OR next_check<=?) ORDER BY next_check,order_id LIMIT 20
            """, LocalDateTime.now());
        int done = 0;
        for (var row : rows) {
            long id = ((Number) row.get("order_id")).longValue();
            String refundNo = (String) row.get("refund_no");
            try {
                if (refundService.compensateOne(id, refundNo)) done++;
            } catch (RuntimeException e) {
                log.warn("退款结果待确认，将按原退款单号查询 orderId={} refundNo={}", id, refundNo, e);
                db.update("""
                    UPDATE refund_record SET next_check=? WHERE order_id=? AND refund_no=?
                      AND status IN ('REQUESTED','PROCESSING')
                    """, LocalDateTime.now().plusMinutes(5), id, refundNo);
            }
        }
        return done;
    }
}
