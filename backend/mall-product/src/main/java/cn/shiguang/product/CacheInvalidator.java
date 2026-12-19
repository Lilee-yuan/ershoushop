package cn.shiguang.product;

import cn.shiguang.common.AfterCommit;
import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.JobLock;
import cn.shiguang.common.ProductChangedEvent;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 商品缓存专用 Transactional Outbox。业务提交前写事件，提交后可重复投递。 */
@Service
public class CacheInvalidator implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(CacheInvalidator.class);
    private static final int MAX_ATTEMPTS = 5;
    private static final String RETRY_JOB = "cache-invalidation-retry";
    private static final Duration RETRY_LEASE = Duration.ofSeconds(60);

    private final CacheService cache;
    private final JdbcTemplate db;
    private final JobLock jobLock;
    private final BizMetrics metrics;
    // afterCommit 时业务连接可能尚未归还。只异步写回投递结果，不在请求线程争抢第二个连接。
    private final ThreadPoolExecutor receipts = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(5000), task -> {
                Thread thread = new Thread(task, "cache-outbox-receipt");
                thread.setDaemon(true);
                return thread;
            });

    CacheInvalidator(CacheService cache, JdbcTemplate db, JobLock jobLock, BizMetrics metrics) {
        this.cache = cache;
        this.db = db;
        this.jobLock = jobLock;
        this.metrics = metrics;
    }

    @Override public void destroy() { receipts.shutdown(); }

    /** 同步监听，沿用发布方事务；写入失败时业务也回滚。非事务事件在单条 INSERT 提交后投递。 */
    @EventListener
    public void onProductChanged(ProductChangedEvent event) {
        long productId = event.productId();
        var key = new GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO cache_invalidation_event(product_id,status) VALUES(?,'PENDING')",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setObject(1, productId > 0 ? productId : null);
            return statement;
        }, key);
        long id = java.util.Objects.requireNonNull(key.getKey()).longValue();
        AfterCommit.run(() -> {
            String error = deliver(productId);
            try {
                receipts.execute(() -> {
                    try {
                        recordResult(id, 0, error);
                    } catch (RuntimeException e) {
                        log.warn("缓存投递结果未写回，保留事件待重试 id={}", id, e);
                    }
                });
            } catch (RejectedExecutionException full) {
                log.warn("缓存投递结果队列不可用，保留事件待重试 id={}", id);
            }
        });
    }

    private String deliver(long productId) {
        try {
            evict(productId);
            return null;
        } catch (RuntimeException ex) {
            log.warn("商品缓存失效失败 productId={}", productId, ex);
            String error = String.valueOf(ex.getMessage());
            return error.substring(0, Math.min(error.length(), 480));
        }
    }

    private void process(long eventId) {
        var rows = db.queryForList("""
            SELECT product_id,attempts FROM cache_invalidation_event
            WHERE id=? AND status IN ('PENDING','FAILED') AND attempts<?
              AND (next_retry_at IS NULL OR next_retry_at<=NOW(3))
            """, eventId, MAX_ATTEMPTS);
        if (rows.isEmpty()) return;
        var row = rows.get(0);
        long productId = row.get("product_id") == null ? 0L : ((Number) row.get("product_id")).longValue();
        recordResult(eventId, ((Number) row.get("attempts")).intValue(), deliver(productId));
    }

    // 首次回执和扫描可能交错。按尝试次数做条件更新，迟到的失败不能覆盖已完成的事件。
    private void recordResult(long id, int previous, String error) {
        int attempts = previous + 1;
        String status = error == null ? "DONE" : attempts >= MAX_ATTEMPTS ? "DEAD" : "FAILED";
        int updated = db.update("""
            UPDATE cache_invalidation_event SET status=?, attempts=?, last_error=?,
              next_retry_at=IF(?='FAILED',DATE_ADD(NOW(3), INTERVAL ? SECOND),NULL)
            WHERE id=? AND attempts=? AND status IN ('PENDING','FAILED')
            """, status, attempts, error, status, 10L * attempts, id, previous);
        if (updated == 1 && "DEAD".equals(status)) {
            metrics.outboxDead();
            log.error("商品缓存失效已达重试上限，请核查事件 id={}", id);
        }
    }

    /** 真正执行缓存失效：4 个动作合并为一次 Redis pipeline，任一步异常都会向上抛出，由调用方记录并等待重试。 */
    void evict(long productId) {
        java.util.List<String> keys = new java.util.ArrayList<>(3);
        keys.add("home");
        keys.add("hot");
        if (productId > 0) keys.add("detail:" + productId);
        cache.evictAndBump(keys, "catalog");
    }

    /**
     * 定时补偿：重试未完成且到达重试时间的失效事件（含应用重启前遗留的 PENDING/FAILED）。
     * 多实例部署时通过数据库租约锁（60s）互斥，同一时刻仅一个实例扫描补偿；未获取到锁直接跳过本轮。
     */
    @Scheduled(fixedDelayString = "${cache.retry-ms:10000}", initialDelayString = "${cache.retry-initial-ms:20000}")
    public void retryPending() {
        boolean locked;
        try {
            locked = jobLock.tryLock(RETRY_JOB, RETRY_LEASE);
        } catch (Exception e) {
            log.warn("缓存失效补偿获取互斥锁失败，本轮跳过：{}", e.getMessage());
            return;
        }
        if (!locked) return;
        try {
            List<Long> ids;
            try {
                ids = db.queryForList("""
                    SELECT id FROM cache_invalidation_event
                    WHERE status IN ('PENDING','FAILED') AND attempts < ?
                      AND (next_retry_at IS NULL OR next_retry_at <= NOW(3))
                    ORDER BY id LIMIT 50
                    """, Long.class, MAX_ATTEMPTS);
            } catch (Exception e) {
                log.warn("缓存失效补偿查询失败：{}", e.getMessage());
                return;
            }
            for (Long id : ids) {
                try {
                    process(id);
                } catch (Exception e) {
                    log.warn("缓存失效重试异常：event={} err={}", id, e.getMessage());
                }
            }
        } finally {
            try {
                jobLock.unlock(RETRY_JOB);
            } catch (Exception e) {
                log.warn("缓存失效补偿释放互斥锁失败（租约到期后自动释放）：{}", e.getMessage());
            }
        }
    }
}
