package cn.shiguang.ai;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 阶段十一 · AI 成本业务指标（随 /actuator/prometheus 暴露，供「AI 成本超日限额 80%」告警规则使用）：
 *  - mall_ai_cost_today：当日（自然日）CNY 计价的 AI 调用累计成本；
 *  - mall_ai_daily_limit：当日已配置的 AI 预算上限（未配置为 0，表示不限额）；
 *  - mall_ai_budget_usage_ratio：当日累计成本 / 日限额（未配置限额时为 0）。
 * 数据最多缓存 10 秒，避免频繁抓取放大数据库压力。
 */
@Component
class AiCostMetrics {
    private static final long CACHE_MS = 10_000L;
    private final JdbcTemplate db;
    private volatile long loadedAt = 0;
    private volatile double costToday = 0;
    private volatile double dailyLimit = 0;

    AiCostMetrics(JdbcTemplate db, MeterRegistry registry) {
        this.db = db;
        Gauge.builder("mall_ai_cost_today", this, AiCostMetrics::costToday)
                .description("AI 当日累计成本（CNY）").register(registry);
        Gauge.builder("mall_ai_daily_limit", this, AiCostMetrics::dailyLimit)
                .description("AI 当日预算上限（CNY，0 表示未配置）").register(registry);
        Gauge.builder("mall_ai_budget_usage_ratio", this, AiCostMetrics::usageRatio)
                .description("AI 当日预算使用率（成本/限额）").register(registry);
    }

    double costToday() {
        refresh();
        return costToday;
    }

    double dailyLimit() {
        refresh();
        return dailyLimit;
    }

    double usageRatio() {
        refresh();
        return dailyLimit > 0 ? Math.min(2.0, costToday / dailyLimit) : 0;
    }

    private synchronized void refresh() {
        long now = System.currentTimeMillis();
        if (now - loadedAt < CACHE_MS) return;
        try {
            BigDecimal cost = db.queryForObject("""
                SELECT COALESCE(SUM(cost), 0) FROM ai_call_log
                WHERE currency='CNY' AND created_at >= CURDATE() AND created_at < DATE_ADD(CURDATE(), INTERVAL 1 DAY)
                """, BigDecimal.class);
            BigDecimal limit = db.queryForObject("SELECT amount FROM ai_daily_budget WHERE business_date=CURDATE() AND currency='CNY'",
                    BigDecimal.class);
            costToday = cost == null ? 0 : cost.doubleValue();
            dailyLimit = limit == null ? 0 : limit.doubleValue();
        } catch (Exception e) {
            // 查询失败保留上一次快照，指标不清零为 NaN，避免引发误告警抖动。
        } finally {
            loadedAt = now;
        }
    }
}
