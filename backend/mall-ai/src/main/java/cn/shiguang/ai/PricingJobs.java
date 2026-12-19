package cn.shiguang.ai;

import cn.shiguang.common.JobLock;
import java.time.Duration;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定价定时任务（Asia/Shanghai）：
 * - 每日 02:00 全量因子快照；
 * - 每日 02:30 生成调价建议单（默认仅试算，回测通过且人工启用 auto_enabled 后正常单自动生效）；
 * - 每周一 03:00 生成上周定价策略周报（PRICE_REPORT）。
 * 多实例部署时通过数据库租约锁（JobLock / scheduled_job_lock）互斥，同一时刻只有一个实例执行；
 * 租约取 2 小时（大于任务最长耗时），实例异常退出后到期自动可被其他实例接管。所有任务异常只记录日志，不影响服务；
 * 也可通过 /api/admin/pricing/* 手工触发。
 */
@Component
class PricingJobs {
    private static final Logger log = LoggerFactory.getLogger(PricingJobs.class);
    private static final Duration LEASE = Duration.ofHours(2);

    private final PricingOrderService orders;
    private final PricingReportService reports;
    private final JobLock jobLock;

    PricingJobs(PricingOrderService orders, PricingReportService reports, JobLock jobLock) {
        this.orders = orders;
        this.reports = reports;
        this.jobLock = jobLock;
    }

    @Scheduled(cron = "${pricing.snapshot-cron:0 0 2 * * *}", zone = "Asia/Shanghai")
    void dailySnapshot() {
        runLocked("pricing-daily-snapshot", () -> {
            try {
                var r = orders.snapshot(LocalDate.now());
                log.info("定价因子快照完成：{}", r);
            } catch (Exception e) {
                log.error("定价因子快照失败", e);
            }
        });
    }

    @Scheduled(cron = "${pricing.daily-cron:0 30 2 * * *}", zone = "Asia/Shanghai")
    void dailySuggestions() {
        runLocked("pricing-daily-suggestions", () -> {
            try {
                var r = orders.run(LocalDate.now(), null);
                log.info("每日调价建议单生成完成：date={} created={} refreshed={} pending={} applied={} manual={}",
                        r.get("businessDate"), r.get("created"), r.get("refreshed"), r.get("pending"), r.get("applied"), r.get("manualReview"));
            } catch (Exception e) {
                log.error("每日调价建议单生成失败", e);
            }
        });
    }

    @Scheduled(cron = "${pricing.weekly-report-cron:0 0 3 * * MON}", zone = "Asia/Shanghai")
    void weeklyReport() {
        runLocked("pricing-weekly-report", () -> {
            try {
                LocalDate end = LocalDate.now().minusDays(1);
                var r = reports.generate(end.minusDays(6), end, null);
                log.info("定价策略周报生成完成：reportId={} period={}~{}", r.get("id"), r.get("periodStart"), r.get("periodEnd"));
            } catch (Exception e) {
                log.error("定价策略周报生成失败", e);
            }
        });
    }

    /** 获取数据库租约锁后执行任务；未获取到锁说明其他实例正在执行，本次直接跳过。 */
    private void runLocked(String job, Runnable task) {
        boolean locked;
        try {
            locked = jobLock.tryLock(job, LEASE);
        } catch (Exception e) {
            log.error("定时任务 {} 获取互斥锁失败，跳过本次执行：{}", job, e.getMessage());
            return;
        }
        if (!locked) {
            log.info("定时任务 {} 正由其他实例执行（持锁者 {}），本实例跳过", job, jobLock.owner());
            return;
        }
        try {
            task.run();
        } finally {
            try {
                jobLock.unlock(job);
            } catch (Exception e) {
                log.warn("定时任务 {} 释放互斥锁失败（租约到期后自动释放）：{}", job, e.getMessage());
            }
        }
    }
}
