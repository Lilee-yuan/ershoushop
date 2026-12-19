package cn.shiguang.common;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 定时任务数据库租约锁单测（H2 MySQL 模式，真实执行 JdbcJobLock 的 SQL）：
 * 互斥、释放后抢占、租约过期抢占、旧持有者不能误释放新锁、同实例续租、不同任务互不影响。
 */
class JobLockTest {
    private JdbcTemplate db;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:joblock_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("""
            CREATE TABLE scheduled_job_lock (
              job_name VARCHAR(96) NOT NULL PRIMARY KEY,
              owner VARCHAR(128) NOT NULL,
              locked_at TIMESTAMP(3) NOT NULL,
              locked_until TIMESTAMP(3) NOT NULL,
              updated_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3)
            )
            """);
    }

    @Test
    void onlyOneInstanceAcquiresUntilReleased() {
        JdbcJobLock a = new JdbcJobLock(db, "node-a");
        JdbcJobLock b = new JdbcJobLock(db, "node-b");
        assertTrue(a.tryLock("pricing-daily-snapshot", Duration.ofMinutes(30)));
        assertFalse(b.tryLock("pricing-daily-snapshot", Duration.ofMinutes(30)));
        assertEquals("node-a", db.queryForObject("SELECT owner FROM scheduled_job_lock WHERE job_name='pricing-daily-snapshot'", String.class));

        a.unlock("pricing-daily-snapshot");
        assertTrue(b.tryLock("pricing-daily-snapshot", Duration.ofMinutes(30)));
        assertFalse(a.tryLock("pricing-daily-snapshot", Duration.ofMinutes(30)));
    }

    @Test
    void expiredLeaseCanBeTakenOverAndOldOwnerCannotReleaseNewLock() {
        JdbcJobLock a = new JdbcJobLock(db, "node-a");
        JdbcJobLock b = new JdbcJobLock(db, "node-b");
        assertTrue(a.tryLock("cache-invalidation-retry", Duration.ofSeconds(60)));

        // 模拟实例 A 异常退出、租约到期。
        db.update("UPDATE scheduled_job_lock SET locked_until=? WHERE job_name=?", LocalDateTime.now().minusSeconds(5), "cache-invalidation-retry");

        assertTrue(b.tryLock("cache-invalidation-retry", Duration.ofSeconds(60)));
        // A 恢复后尝试释放：owner 不匹配，不得释放 B 持有的锁。
        a.unlock("cache-invalidation-retry");
        assertEquals("node-b", db.queryForObject("SELECT owner FROM scheduled_job_lock WHERE job_name='cache-invalidation-retry'", String.class));
        assertTrue(db.queryForObject("SELECT locked_until FROM scheduled_job_lock WHERE job_name='cache-invalidation-retry'", LocalDateTime.class)
                .isAfter(LocalDateTime.now().minusSeconds(1)));
        assertFalse(new JdbcJobLock(db, "node-c").tryLock("cache-invalidation-retry", Duration.ofSeconds(60)));
    }

    @Test
    void sameOwnerRenewsAndJobsAreIndependent() {
        JdbcJobLock a = new JdbcJobLock(db, "node-a");
        JdbcJobLock b = new JdbcJobLock(db, "node-b");
        assertTrue(a.tryLock("job-1", Duration.ofSeconds(10)));
        assertTrue(a.tryLock("job-1", Duration.ofSeconds(120))); // 同实例续租
        assertFalse(b.tryLock("job-1", Duration.ofSeconds(10)));
        assertTrue(b.tryLock("job-2", Duration.ofSeconds(10))); // 不同任务互不影响
        assertEquals("node-a", a.owner());
    }

    @Test
    void defaultOwnerIsGeneratedWhenBlank() {
        JdbcJobLock lock = new JdbcJobLock(db, "");
        assertNotNull(lock.owner());
        assertFalse(lock.owner().isBlank());
        assertTrue(lock.tryLock("job-default", Duration.ofSeconds(10)));
    }
}
