package cn.shiguang.common;

import java.net.InetAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 基于 MySQL 表的定时任务互斥锁：
 *  - scheduled_job_lock 以 job_name 为主键，每行记录 owner / locked_at / locked_until；
 *  - tryLock 先尝试条件更新抢占过期锁或本实例已持有的锁；影响 0 行时尝试插入新行；主键冲突说明被其他实例持有；
 *  - unlock 仅释放 owner 匹配的锁，避免租约过期被抢占后旧实例误释放新持有者的锁；
 *  - 时间使用应用节点本地时间（需保证节点间 NTP 同步），租约作为实例崩溃的兜底。
 */
@Component
public class JdbcJobLock implements JobLock {
    private static final Logger log = LoggerFactory.getLogger(JdbcJobLock.class);

    private final JdbcTemplate db;
    private final String owner;

    public JdbcJobLock(JdbcTemplate db, @Value("${job-lock.owner:}") String configuredOwner) {
        this.db = db;
        this.owner = configuredOwner == null || configuredOwner.isBlank() ? defaultOwner() : configuredOwner.trim();
    }

    private static String defaultOwner() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "host";
        }
        return host + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @Override
    public String owner() {
        return owner;
    }

    @Override
    public boolean tryLock(String job, Duration lease) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime until = now.plus(lease);
        int updated = db.update("""
            UPDATE scheduled_job_lock SET owner=?, locked_at=?, locked_until=?
            WHERE job_name=? AND (locked_until <= ? OR owner=?)
            """, owner, now, until, job, now, owner);
        if (updated > 0) return true;
        try {
            int inserted = db.update(
                    "INSERT INTO scheduled_job_lock(job_name, owner, locked_at, locked_until) VALUES(?,?,?,?)",
                    job, owner, now, until);
            return inserted == 1;
        } catch (DuplicateKeyException e) {
            // 行已存在且租约未过期、持有者不是本实例：被其他实例占用。
            return false;
        } catch (Exception e) {
            log.warn("定时任务锁写入失败：job={} err={}", job, e.getMessage());
            throw e;
        }
    }

    @Override
    public void unlock(String job) {
        // 置为过去时间立即失效（避免 DATETIME(3)/TIMESTAMP(3) 四舍五入导致同毫秒内其他实例仍判定未过期）。
        db.update("UPDATE scheduled_job_lock SET locked_until=? WHERE job_name=? AND owner=?",
                LocalDateTime.now().minusSeconds(1), job, owner);
    }
}
