package cn.shiguang.recycle;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 余额提现闭环回归（H2 MySQL 模式）：申请扣减余额并写 WITHDRAW 流水，审核打款或驳回退回余额（ADJUST 流水）；
 * 金额/收款方式/账号/余额不足等校验；管理端列表状态筛选与分页；重复处理拒绝。
 */
class WithdrawServiceTest {
    private static final Identity USER = new Identity(1L, "MEMBER", "sid");
    private static final Identity OTHER = new Identity(2L, "MEMBER", "sid2");
    private static final long ADMIN = 900L;

    private JdbcTemplate db;
    private WithdrawService service;
    private BalanceService balanceService;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:withdraw_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE member(id BIGINT PRIMARY KEY, nickname VARCHAR(80), phone VARCHAR(24))");
        db.execute("""
            CREATE TABLE member_balance(id BIGINT AUTO_INCREMENT PRIMARY KEY, member_id BIGINT UNIQUE,
              balance DECIMAL(12,2), version BIGINT DEFAULT 0)
            """);
        db.execute("""
            CREATE TABLE balance_log(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              member_id BIGINT, change_type VARCHAR(24), amount DECIMAL(12,2), balance_after DECIMAL(12,2),
              ref_id BIGINT, ref_no VARCHAR(64), remark VARCHAR(255))
            """);
        db.execute("""
            CREATE TABLE withdraw_request(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, member_id BIGINT, withdraw_no VARCHAR(48) UNIQUE,
              amount DECIMAL(12,2), account_type VARCHAR(16), account_info VARCHAR(200), status VARCHAR(16),
              operator_id BIGINT, remark VARCHAR(255), handled_at TIMESTAMP)
            """);
        db.update("INSERT INTO member(id,nickname,phone) VALUES(1,'山间读者','13800000001')");
        db.update("INSERT INTO member(id,nickname,phone) VALUES(2,'另一位会员','13900000002')");
        db.update("INSERT INTO member_balance(member_id,balance,version) VALUES(1,100.00,0)");
        db.update("INSERT INTO member_balance(member_id,balance,version) VALUES(2,10.00,0)");
        service = new WithdrawService(db);
        balanceService = new BalanceService(db);
    }

    private BigDecimal balance(long memberId) {
        return db.queryForObject("SELECT balance FROM member_balance WHERE member_id=?", BigDecimal.class, memberId);
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyDeductsBalanceThenApproveMarksPaid() {
        Map<String, Object> applied = service.apply(USER, new BigDecimal("30.50"), "WECHAT", " wx_test_01 ");
        assertEquals("REQUESTED", applied.get("status"));
        assertEquals("30.50", applied.get("amount"));
        assertEquals("69.50", applied.get("balanceAfter"));
        long id = Long.parseLong(String.valueOf(applied.get("id")));
        assertEquals(0, new BigDecimal("69.50").compareTo(balance(1)));
        Map<String, Object> log = db.queryForMap("SELECT change_type,amount,balance_after,ref_no,remark FROM balance_log WHERE member_id=1 ORDER BY id DESC LIMIT 1");
        assertEquals("WITHDRAW", log.get("change_type"));
        assertEquals(0, new BigDecimal("-30.50").compareTo((BigDecimal) log.get("amount")));
        assertEquals("余额提现申请（微信）", log.get("remark"));

        Map<String, Object> adminList = service.adminList("REQUESTED", 1, 20);
        assertEquals(1L, ((Number) adminList.get("total")).longValue());
        List<Map<String, Object>> items = (List<Map<String, Object>>) adminList.get("items");
        assertEquals("山间读者", items.get(0).get("memberNickname"));
        assertEquals("13800000001", items.get(0).get("memberPhone"));
        assertEquals("wx_test_01", items.get(0).get("accountInfo"));

        Map<String, Object> approved = service.approve(ADMIN, id, " 已通过微信转账 ");
        assertEquals("PAID", approved.get("status"));
        assertEquals("已通过微信转账", approved.get("remark"));
        assertEquals("PAID", db.queryForObject("SELECT status FROM withdraw_request WHERE id=?", String.class, id));
        assertNotNull(db.queryForObject("SELECT handled_at FROM withdraw_request WHERE id=?", Object.class, id));
        assertEquals(0, new BigDecimal("69.50").compareTo(balance(1)), "打款确认不再变动余额");
        BusinessException again = assertThrows(BusinessException.class, () -> service.approve(ADMIN, id, "重复"));
        assertEquals(ErrorCode.CONFLICT, again.code());
    }

    @Test
    void rejectReturnsBalanceAndLogsAdjust() {
        Map<String, Object> applied = service.apply(USER, new BigDecimal("15.00"), "ALIPAY", "reader@example.com");
        long id = Long.parseLong(String.valueOf(applied.get("id")));
        assertEquals(0, new BigDecimal("85.00").compareTo(balance(1)));
        Map<String, Object> rejected = service.reject(ADMIN, id, "收款账号有误");
        assertEquals("REJECTED", rejected.get("status"));
        assertEquals("收款账号有误", rejected.get("remark"));
        assertEquals(0, new BigDecimal("100.00").compareTo(balance(1)), "驳回后余额原路退回");
        Map<String, Object> log = db.queryForMap("SELECT change_type,amount,balance_after,remark FROM balance_log WHERE member_id=1 ORDER BY id DESC LIMIT 1");
        assertEquals("ADJUST", log.get("change_type"));
        assertEquals(0, new BigDecimal("15.00").compareTo((BigDecimal) log.get("amount")));
        assertEquals("提现驳回退回余额", log.get("remark"));
        assertNotNull(db.queryForObject("SELECT handled_at FROM withdraw_request WHERE id=?", Object.class, id));
        BusinessException again = assertThrows(BusinessException.class, () -> service.reject(ADMIN, id, "再次驳回"));
        assertEquals(ErrorCode.CONFLICT, again.code());

        // 驳回后会员可重新申请
        Map<String, Object> reapply = service.apply(USER, new BigDecimal("20.00"), "BANK", "6222 0000 1111 2222 张三");
        assertEquals("REQUESTED", reapply.get("status"));
        assertEquals(0, new BigDecimal("80.00").compareTo(balance(1)));
    }

    @Test
    void validationsRejectInvalidRequestsWithoutChangingBalance() {
        BusinessException nullAmount = assertThrows(BusinessException.class, () -> service.apply(USER, null, "WECHAT", "wx1"));
        assertEquals(ErrorCode.INVALID, nullAmount.code());
        BusinessException tooSmall = assertThrows(BusinessException.class, () -> service.apply(USER, new BigDecimal("0.99"), "WECHAT", "wx1"));
        assertEquals(ErrorCode.INVALID, tooSmall.code());
        BusinessException tooLarge = assertThrows(BusinessException.class, () -> service.apply(USER, new BigDecimal("50000.01"), "WECHAT", "wx1"));
        assertEquals(ErrorCode.INVALID, tooLarge.code());
        BusinessException fraction = assertThrows(BusinessException.class, () -> service.apply(USER, new BigDecimal("1.234"), "WECHAT", "wx1"));
        assertEquals(ErrorCode.INVALID, fraction.code());
        BusinessException badType = assertThrows(BusinessException.class, () -> service.apply(USER, new BigDecimal("5.00"), "PAYPAL", "a"));
        assertEquals(ErrorCode.INVALID, badType.code());
        BusinessException badInfo = assertThrows(BusinessException.class, () -> service.apply(USER, new BigDecimal("5.00"), "WECHAT", " "));
        assertEquals(ErrorCode.INVALID, badInfo.code());
        BusinessException poor = assertThrows(BusinessException.class, () -> service.apply(USER, new BigDecimal("150.00"), "WECHAT", "wx1"));
        assertEquals(ErrorCode.CONFLICT, poor.code());
        assertTrue(poor.getMessage().contains("余额不足"));

        assertEquals(0, new BigDecimal("100.00").compareTo(balance(1)));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM withdraw_request", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM balance_log", Integer.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void listsAreScopedAndFiltered() {
        service.apply(USER, new BigDecimal("10.00"), "WECHAT", "wx_member1");
        Map<String, Object> m2 = service.apply(OTHER, new BigDecimal("5.00"), "WECHAT", "wx_member2");
        long id2 = Long.parseLong(String.valueOf(m2.get("id")));
        service.approve(ADMIN, id2, null);

        List<Map<String, Object>> mine = service.myList(USER);
        assertEquals(1, mine.size());
        assertEquals("wx_member1", mine.get(0).get("accountInfo"));
        assertEquals("REQUESTED", mine.get(0).get("status"));
        List<Map<String, Object>> mine2 = service.myList(OTHER);
        assertEquals(1, mine2.size());
        assertEquals("PAID", mine2.get(0).get("status"));

        Map<String, Object> all = service.adminList(null, 1, 20);
        assertEquals(2L, ((Number) all.get("total")).longValue());
        assertEquals(2, ((List<?>) all.get("items")).size());
        Map<String, Object> paid = service.adminList("PAID", 1, 20);
        assertEquals(1L, ((Number) paid.get("total")).longValue());
        assertEquals("wx_member2", ((List<Map<String, Object>>) paid.get("items")).get(0).get("accountInfo"));
        Map<String, Object> empty = service.adminList("REJECTED", 1, 20);
        assertEquals(0L, ((Number) empty.get("total")).longValue());
        BusinessException bad = assertThrows(BusinessException.class, () -> service.adminList("UNKNOWN", 1, 20));
        assertEquals(ErrorCode.INVALID, bad.code());
        BusinessException missing = assertThrows(BusinessException.class, () -> service.approve(ADMIN, 999L, null));
        assertEquals(ErrorCode.MISSING, missing.code());

        // 余额流水接口返回 id、备注与按时间倒序
        List<Map<String, Object>> logs = balanceService.logs(1L);
        assertEquals(1, logs.size());
        assertEquals("WITHDRAW", logs.get(0).get("changeType"));
        assertEquals("余额提现申请（微信）", logs.get(0).get("remark"));
        assertNotNull(logs.get(0).get("id"));
    }
}
