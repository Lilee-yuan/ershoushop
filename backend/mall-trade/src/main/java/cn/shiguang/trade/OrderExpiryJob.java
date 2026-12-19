package cn.shiguang.trade;

import cn.shiguang.common.JobLock;
import java.time.Duration;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 超时关单：定时扫描过期未支付订单，释放预留库存。
 * 图书可售 +n、预留 -n，服装恢复在库。与主动取消共用释放流程。
 * 多实例部署时通过数据库租约锁互斥（30s 租约），避免重复扫描与日志噪音；关单本身为条件更新，天然幂等。
 */
@Component
@EnableScheduling
class OrderExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(OrderExpiryJob.class);
    private static final String JOB = "order-expiry";
    private static final Duration LEASE = Duration.ofSeconds(30);

    private final OrderService orderService;
    private final PayService payments;
    private final JdbcTemplate db;
    private final JobLock jobLock;

    OrderExpiryJob(OrderService orderService, JobLock jobLock, PayService payments, JdbcTemplate db) {
        this.orderService = orderService;
        this.jobLock = jobLock;
        this.payments = payments;
        this.db = db;
    }

    @Scheduled(fixedDelay = 30_000)
    void run() {
        boolean locked;
        try {
            locked = jobLock.tryLock(JOB, LEASE);
        } catch (Exception e) {
            log.warn("超时关单任务获取互斥锁失败，本轮跳过：{}", e.getMessage());
            return;
        }
        if (!locked) return;
        try {
            LocalDateTime now = LocalDateTime.now();
            expireOrders(now);
            reconcilePayments(now);
        } finally {
            try {
                jobLock.unlock(JOB);
            } catch (Exception e) {
                log.warn("超时关单任务释放互斥锁失败（租约到期后自动释放）：{}", e.getMessage());
            }
        }
    }

    /** 批量扫描不持锁，逐单经 Spring 代理进入事务，单笔渠道故障不影响其他订单。 */
    int expireOrders(LocalDateTime now) {
        var ids = db.queryForList("""
            SELECT o.id FROM order_master o LEFT JOIN pay_record p ON p.order_id=o.id
            WHERE o.status='CREATED' AND o.expires_at<=?
            ORDER BY COALESCE(p.next_check,o.expires_at),o.id LIMIT 100
            """, Long.class, now);
        int closed = 0;
        for (long id : ids) {
            try {
                if (orderService.expireOne(id, now)) closed++;
            } catch (RuntimeException e) {
                log.warn("超时关单暂未完成，保留库存，下轮重试 orderId={}", id, e);
                db.update("UPDATE pay_record SET next_check=? WHERE order_id=? AND status IN ('CREATED','PAYING','UNKNOWN')",
                        now.plusSeconds(30), id);
            }
        }
        return closed;
    }

    void reconcilePayments(LocalDateTime now) {
        var due = db.queryForList("""
            SELECT p.pay_no FROM pay_record p JOIN order_master o ON o.id=p.order_id
            WHERE p.channel='WECHAT' AND p.status IN ('PAYING','UNKNOWN','CREATED')
              AND o.status='CREATED' AND o.expires_at>? AND p.next_check<=?
            ORDER BY p.next_check,p.id LIMIT 20
            """, String.class, now, now);
        for (String payNo : due) {
            if (db.update("""
                UPDATE pay_record SET next_check=? WHERE pay_no=? AND next_check<=?
                  AND channel='WECHAT' AND status IN ('PAYING','UNKNOWN','CREATED')
                """, now.plusMinutes(1), payNo, now) != 1) continue;
            try {
                var result = payments.queryPayment(payNo);
                if (result != null) payments.reconcile(result);
            } catch (RuntimeException e) {
                log.warn("微信查单未完成，稍后重试 payNo={}", payNo, e);
            }
        }
    }
}
