package cn.shiguang.common;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Arrays;
import org.springframework.stereotype.Component;

/**
 * 业务指标（Micrometer，随 /actuator/prometheus 暴露）：
 *  - mall_orders_total：订单创建成功累计（Micrometer 计数器 mall_orders 加 _total 后缀；配合 rate() 即订单创建 QPS）；
 *  - mall_pay_success_total / mall_pay_failed_total：支付回调成功/失败累计；
 *  - mall_pay_success_rate：近 5 分钟滚动窗口支付成功率（默认 1.0，无支付时不会误告警）。
 */
@Component
public class BizMetrics {
    private static final int BUCKETS = 10;
    private static final long BUCKET_MS = 30_000L; // 10 × 30s = 5 分钟滚动窗口

    private final Counter refundUncertain;
    private final Counter refundClosed;
    private final Counter latePayments;
    private final Counter outboxDead;
    private final Counter ordersCreated;
    private final Counter paySuccess;
    private final Counter payFailed;
    private final long[] attempts = new long[BUCKETS];
    private final long[] success = new long[BUCKETS];
    private long lastBucket = 0;

    public BizMetrics(MeterRegistry registry) {
        refundUncertain = registry.counter("mall_refund_uncertain");
        refundClosed = registry.counter("mall_refund_closed");
        latePayments = registry.counter("mall_late_payments");
        outboxDead = registry.counter("mall_cache_outbox_dead");
        ordersCreated = Counter.builder("mall_orders")
                .description("订单创建成功次数").register(registry);
        paySuccess = Counter.builder("mall_pay_success")
                .description("支付回调成功次数").register(registry);
        payFailed = Counter.builder("mall_pay_failed")
                .description("支付回调失败次数").register(registry);
        Gauge.builder("mall_pay_success_rate", this, BizMetrics::successRate)
                .description("近 5 分钟滚动窗口支付成功率").register(registry);
    }

    public void orderCreated() {
        AfterCommit.run(ordersCreated::increment);
    }

    public void refundUncertain() { refundUncertain.increment(); }
    public void refundClosed() { AfterCommit.run(refundClosed::increment); }
    public void latePayment() { AfterCommit.run(latePayments::increment); }
    public void outboxDead() { outboxDead.increment(); }

    public void payAttempt(boolean ok) {
        AfterCommit.run(() -> recordAttempt(ok));
    }

    private synchronized void recordAttempt(boolean ok) {
        long bucket = System.currentTimeMillis() / BUCKET_MS;
        rotate(bucket);
        int idx = (int) (bucket % BUCKETS);
        attempts[idx]++;
        if (ok) {
            success[idx]++;
            paySuccess.increment();
        } else {
            payFailed.increment();
        }
    }

    private void rotate(long bucket) {
        if (lastBucket == 0) {
            lastBucket = bucket;
            return;
        }
        long delta = bucket - lastBucket;
        if (delta <= 0) return;
        if (delta >= BUCKETS) {
            Arrays.fill(attempts, 0);
            Arrays.fill(success, 0);
        } else {
            for (long k = 1; k <= delta; k++) {
                int idx = (int) ((lastBucket + k) % BUCKETS);
                attempts[idx] = 0;
                success[idx] = 0;
            }
        }
        lastBucket = bucket;
    }

    /** 近 5 分钟支付成功率；窗口内无支付尝试返回 1.0，避免低峰误触发成功率告警。 */
    public synchronized double successRate() {
        long totalAttempts = 0;
        long totalSuccess = 0;
        long bucket = System.currentTimeMillis() / BUCKET_MS;
        if (lastBucket == 0 || bucket - lastBucket >= BUCKETS) return 1.0; // 窗口内无支付尝试
        for (long b = Math.max(0, lastBucket - BUCKETS + 1); b <= lastBucket; b++) {
            int idx = (int) (b % BUCKETS);
            totalAttempts += attempts[idx];
            totalSuccess += success[idx];
        }
        if (totalAttempts == 0) return 1.0;
        return (double) totalSuccess / totalAttempts;
    }
}
