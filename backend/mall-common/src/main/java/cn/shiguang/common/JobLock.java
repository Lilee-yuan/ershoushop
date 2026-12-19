package cn.shiguang.common;

import java.time.Duration;

/**
 * 定时任务多实例互斥锁（带租约）。
 * 单库 MySQL 实现见 {@link JdbcJobLock}（scheduled_job_lock 表），不引入额外分布式组件；
 * 持锁实例崩溃未释放时，租约到期后其他实例可自动抢占。
 */
public interface JobLock {
    /** 尝试获取任务锁：成功返回 true；已被其他实例持有且租约未到期返回 false。同一实例重复获取视为续租。 */
    boolean tryLock(String job, Duration lease);

    /** 释放当前实例持有的锁（仅当 owner 匹配时生效）；租约为最终兜底。 */
    void unlock(String job);

    /** 当前实例标识，用于排查锁持有者。 */
    String owner();
}
