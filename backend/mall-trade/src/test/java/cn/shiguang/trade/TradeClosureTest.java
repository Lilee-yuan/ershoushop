package cn.shiguang.trade;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 真实上线可运营闭环回归（H2 MySQL 模式，执行贸易模块真实 SQL）：
 *  - 管理端订单列表/详情/关键词检索/发货必填运单号并展示给会员；退款申请阻止发货；
 *  - 余额支付整单（扣余额 + 流水 + 库存消耗 + 支付单切换）与余额不足拒绝；
 *  - 会员申请退款 → 管理员驳回 → 重新申请 → 管理员同意：余额支付原路退回余额且未发货库存只退回一次；
 *  - 真实渠道退款 PROCESSING 的补偿查询（处理中延后重试、成功终态、关闭失败后可重新发起）。
 */
class TradeClosureTest {
    private static final long MEMBER = 1L;
    private static final long ADMIN = 900L;
    private static final Identity USER = new Identity(MEMBER, "MEMBER", "sid-test");
    private static final Identity ADMIN_USER = new Identity(ADMIN, "ADMIN", "sid-admin");

    private JdbcTemplate db;
    private OrderService orders;
    private PayService pay;
    private RefundService refunds;
    private StubWxPay wx;
    private TradeNotify notify;
    private AdminTradeController admin;
    private OrderController memberOrders;
    private PayController payController;
    private RefundCompensationJob refundJob;
    private OrderExpiryJob expiry;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final List<Object> events = new ArrayList<>();

    /** 可切换 mock/真实渠道行为的最小桩。 */
    static class StubWxPay implements WxPayService {
        boolean mock = true;
        String refundState = "SUCCESS";
        String refundQueryState = "SUCCESS";
        int refundCalls;
        int queryCalls;
        int closeCalls;
        String tradeState = "NOTPAY";
        boolean failClose;
        boolean failRefund;
        String lastRefundNo;
        Runnable refundInFlight = () -> {};
        Runnable closing = () -> {};

        @Override public ChannelResult queryTradeState(String payNo) {
            return new ChannelResult("QUERY", payNo, "T" + payNo, tradeState, null, 1000L);
        }

        @Override public boolean isMock() { return mock; }
        @Override public Prepay prepay(String payNo, BigDecimal amount, String openid, String description) {
            return new Prepay("mock_" + payNo, repayParams("mock_" + payNo));
        }
        @Override public Map<String, Object> repayParams(String prepayId) { return Map.of("package", "prepay_id=" + prepayId); }
        @Override public ChannelResult verifyNotify(String body, String timestamp, String nonce, String signature, String serial) {
            throw new BusinessException(ErrorCode.WECHAT, "unsupported");
        }
        @Override public String refund(String payNo, String refundNo, BigDecimal refundAmount, BigDecimal totalAmount, String reason) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "退款渠道调用不应持有事务");
            refundCalls++;
            lastRefundNo = refundNo;
            refundInFlight.run();
            if (failRefund) throw new BusinessException(ErrorCode.WECHAT, "渠道超时");
            return refundState;
        }
        @Override public String queryRefund(String refundNo) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "退款查单不应持有事务");
            queryCalls++;
            return refundQueryState;
        }
        @Override public void close(String payNo) {
            closeCalls++;
            closing.run();
            if (failClose) throw new BusinessException(ErrorCode.WECHAT, "close failed");
        }
    }

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:tradeclosure_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        ddl();
        wx = new StubWxPay();
        notify = new TradeNotify(db, (openid, templateId, data, page) -> { });
        BizMetrics metrics = new BizMetrics(registry);
        pay = transactional(new PayService(db, wx, events::add, metrics));
        orders = transactional(new OrderService(db, events::add, metrics, pay));
        refunds = transactional(new RefundService(db, orders, wx, notify,
                new DataSourceTransactionManager(ds), metrics));
        refundJob = new RefundCompensationJob(refunds, null, db);
        expiry = new OrderExpiryJob(orders, null, pay, db);
        admin = new AdminTradeController(db, refunds, notify);
        memberOrders = new OrderController(orders, refunds);
        payController = new PayController(pay, refunds, wx, true);
        seedBase();
    }

    // 与 Spring 生产代理一致，包含包级 @Transactional 方法，测试提交、回滚和并发锁。
    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        var tx = new TransactionInterceptor();
        tx.setTransactionManager(new DataSourceTransactionManager(db.getDataSource()));
        tx.setTransactionAttributeSource(new AnnotationTransactionAttributeSource(false));
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(tx);
        return (T) proxy.getProxy();
    }

    private void ddl() {
        db.execute("CREATE TABLE member(id BIGINT PRIMARY KEY, openid VARCHAR(64), nickname VARCHAR(80), phone VARCHAR(24))");
        db.execute("""
            CREATE TABLE order_master(id BIGINT PRIMARY KEY, order_no VARCHAR(64), member_id BIGINT,
              request_key VARCHAR(64), request_hash VARCHAR(64), goods_amount DECIMAL(10,2), freight DECIMAL(10,2) DEFAULT 0,
              total_amount DECIMAL(10,2), status VARCHAR(20), address_snapshot VARCHAR(1000), expires_at TIMESTAMP,
              shipped_by BIGINT, shipped_at TIMESTAMP, tracking_no VARCHAR(80), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE order_item(id BIGINT PRIMARY KEY, order_id BIGINT, product_id BIGINT, product_type VARCHAR(16),
              sku_id BIGINT, item_code VARCHAR(64), title VARCHAR(160), image VARCHAR(512), unit_price DECIMAL(10,2),
              quantity INT, grade VARCHAR(16))
            """);
        db.execute("""
            CREATE TABLE pay_record(id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id BIGINT UNIQUE, pay_no VARCHAR(64) UNIQUE,
              channel VARCHAR(20), amount DECIMAL(10,2), status VARCHAR(20), transaction_no VARCHAR(96) UNIQUE,
              prepay_id VARCHAR(128), next_check TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE refund_record(order_id BIGINT PRIMARY KEY, refund_no VARCHAR(48) UNIQUE, operator_id BIGINT,
              status VARCHAR(16), amount DECIMAL(10,2), reason VARCHAR(200), initiator VARCHAR(16) DEFAULT 'ADMIN',
              remark VARCHAR(255), next_check TIMESTAMP, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        db.execute("CREATE TABLE member_balance(id BIGINT AUTO_INCREMENT PRIMARY KEY, member_id BIGINT UNIQUE, balance DECIMAL(12,2), version BIGINT DEFAULT 0)");
        db.execute("""
            CREATE TABLE balance_log(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              member_id BIGINT, change_type VARCHAR(24), amount DECIMAL(12,2), balance_after DECIMAL(12,2),
              ref_id BIGINT, ref_no VARCHAR(64), remark VARCHAR(255))
            """);
        db.execute("CREATE TABLE inventory_reservation(id BIGINT AUTO_INCREMENT PRIMARY KEY, order_item_id BIGINT, quantity INT, status VARCHAR(16))");
        db.execute("CREATE TABLE book_sku(sku_id BIGINT PRIMARY KEY, product_id BIGINT, stock_qty INT, locked_qty INT)");
        db.execute("CREATE TABLE clothing_item(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, item_code VARCHAR(64), status VARCHAR(16), locked_order_item_id BIGINT)");
        db.execute("""
            CREATE TABLE inventory_event(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, sku_id BIGINT,
              source_type VARCHAR(32), source_line_id BIGINT, action VARCHAR(32), available_delta INT, locked_delta INT,
              UNIQUE(source_type,source_line_id,action))
            """);
    }

    private void seedBase() {
        db.update("INSERT INTO member(id,nickname,phone) VALUES(?,?,?)", MEMBER, "山间读者", "13800000001");
        db.update("INSERT INTO member(id,nickname,phone) VALUES(2,'其他会员','13900000002')");
    }

    private void setBalance(String amount) {
        if (db.queryForObject("SELECT COUNT(*) FROM member_balance WHERE member_id=?", Integer.class, MEMBER) == 0) {
            db.update("INSERT INTO member_balance(member_id,balance,version) VALUES(?,?,0)", MEMBER, new BigDecimal(amount));
        } else {
            db.update("UPDATE member_balance SET balance=? WHERE member_id=?", new BigDecimal(amount), MEMBER);
        }
    }

    private void seedSku(long skuId, long productId, int stock, int locked) {
        db.update("INSERT INTO book_sku(sku_id,product_id,stock_qty,locked_qty) VALUES(?,?,?,?)", skuId, productId, stock, locked);
    }

    /** 创建订单（含明细、预留库存、SKU、地址 JSON）；payChannel 非空时同时插入成功支付单。 */
    private void createOrder(long orderId, String status, String payChannel, String payStatus, BigDecimal amount,
                             boolean reservedConsumed) {
        long itemId = orderId * 10;
        long productId = 1000 + orderId;
        long skuId = 5000 + orderId;
        db.update("""
            INSERT INTO order_master(id,order_no,member_id,goods_amount,freight,total_amount,status,address_snapshot,expires_at)
            VALUES(?,?,?,?,0,?,?,?,?)
            """, orderId, "O" + orderId, MEMBER, amount, amount, status,
                "{\"recipient\":\"张三\",\"phone\":\"13800000001\",\"region\":\"上海市 浦东新区\",\"detail\":\"测试路 1 号\"}",
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(30)));
        db.update("""
            INSERT INTO order_item(id,order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity,grade)
            VALUES(?,?,?,'BOOK',?,NULL,'测试图书',?,?,1,'GOOD')
            """, itemId, orderId, productId, skuId, "/api/file/test.jpg", amount);
        db.update("INSERT INTO inventory_reservation(order_item_id,quantity,status) VALUES(?,1,?)",
                itemId, reservedConsumed ? "CONSUMED" : "RESERVED");
        seedSku(skuId, productId, 2, reservedConsumed ? 0 : 1);
        if (payChannel != null) {
            db.update("INSERT INTO pay_record(order_id,pay_no,channel,amount,status) VALUES(?,?,?,?,?)",
                    orderId, "P" + orderId, payChannel, amount, payStatus == null ? "SUCCESS" : payStatus);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminOrderListDetailShipAndTrackingVisibleToMember() {
        createOrder(101, "PAID", "WECHAT", "SUCCESS", new BigDecimal("29.00"), false);
        createOrder(102, "PAID", "WECHAT", "SUCCESS", new BigDecimal("18.00"), false);
        db.update("UPDATE order_master SET created_at=? WHERE id=102", Timestamp.valueOf(LocalDateTime.now().plusSeconds(1)));

        List<Map<String, Object>> list = (List<Map<String, Object>>) admin.list("PAID", null, null, null, 1, 20).data();
        assertEquals(2, list.size());
        Map<String, Object> row = list.stream().filter(o -> "102".equals(o.get("id"))).findFirst().orElseThrow();
        assertEquals("山间读者", row.get("memberNickname"));
        assertEquals("13800000001", row.get("memberPhone"));
        assertEquals(1, row.get("itemCount"));
        assertEquals(1, ((List<?>) row.get("items")).size());
        assertEquals("29.00", list.stream().filter(o -> "101".equals(o.get("id"))).findFirst().orElseThrow().get("totalAmount"));
        List<Map<String, Object>> byKeyword = (List<Map<String, Object>>) admin.list(null, null, "O101", null, 1, 20).data();
        assertEquals(1, byKeyword.size());
        assertEquals("101", byKeyword.get(0).get("id"));
        List<Map<String, Object>> byPhone = (List<Map<String, Object>>) admin.list(null, null, "13800000001", null, 1, 20).data();
        assertEquals(2, byPhone.size());

        Map<String, Object> detail = (Map<String, Object>) admin.detail(101).data();
        assertEquals("PAID", detail.get("status"));
        assertEquals("山间读者", detail.get("memberNickname"));
        assertEquals("张三", ((Map<?, ?>) detail.get("address")).get("recipient"));
        assertEquals("WECHAT", ((Map<?, ?>) detail.get("pay")).get("channel"));
        assertNull(detail.get("refund"));
        assertEquals(1, ((List<?>) detail.get("items")).size());

        // 发货必须填写物流单号
        BusinessException noTracking = assertThrows(BusinessException.class,
                () -> admin.ship(ADMIN_USER, 101, new AdminTradeController.ShipReq("  ")));
        assertEquals(ErrorCode.INVALID, noTracking.code());
        assertNull(db.queryForObject("SELECT tracking_no FROM order_master WHERE id=101", String.class));

        admin.ship(ADMIN_USER, 101, new AdminTradeController.ShipReq(" SF1234567890 "));
        assertEquals("SHIPPED", db.queryForObject("SELECT status FROM order_master WHERE id=101", String.class));
        assertEquals("SF1234567890", db.queryForObject("SELECT tracking_no FROM order_master WHERE id=101", String.class));
        assertEquals(ADMIN, db.queryForObject("SELECT shipped_by FROM order_master WHERE id=101", Long.class));

        // 会员端详情可看到物流单号与发货时间；他人订单不可见
        Map<String, Object> memberDetail = (Map<String, Object>) memberOrders.detail(USER, 101).data();
        assertEquals("SHIPPED", memberDetail.get("status"));
        assertEquals("SF1234567890", memberDetail.get("trackingNo"));
        assertNotNull(memberDetail.get("shippedAt"));
        assertEquals("WECHAT", memberDetail.get("payChannel"));
        // 102 属于当前会员；改为他人订单后不可见
        db.update("UPDATE order_master SET member_id=2 WHERE id=102");
        BusinessException notMine = assertThrows(BusinessException.class, () -> memberOrders.detail(USER, 102));
        assertEquals(ErrorCode.MISSING, notMine.code());
        // 重复发货/未支付发货拒绝并给出原因
        BusinessException again = assertThrows(BusinessException.class,
                () -> admin.ship(ADMIN_USER, 101, new AdminTradeController.ShipReq("SF2")));
        assertEquals(ErrorCode.CONFLICT, again.code());
        assertTrue(again.getMessage().contains("已支付待发货"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void memberRefundApplyRejectReapplyAndAdminApproveRestoresStockAndBalance() {
        setBalance("50.00");
        createOrder(201, "CREATED", null, null, new BigDecimal("25.50"), false);
        Map<String, Object> paid = (Map<String, Object>) payController.payWithBalance(USER, 201).data();
        assertEquals("BALANCE", paid.get("channel"));
        assertEquals(Boolean.TRUE, paid.get("paid"));
        assertEquals("24.50", paid.get("balanceAfter"));
        assertEquals("PAID", db.queryForObject("SELECT status FROM order_master WHERE id=201", String.class));
        assertEquals(0, new BigDecimal("24.50").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));
        Map<String, Object> payLog = db.queryForMap("SELECT change_type,amount,balance_after,remark FROM balance_log WHERE member_id=1 ORDER BY id DESC LIMIT 1");
        assertEquals("ORDER_PAY", payLog.get("change_type"));
        assertEquals(0, new BigDecimal("-25.50").compareTo((BigDecimal) payLog.get("amount")));
        assertEquals("订单余额支付", payLog.get("remark"));
        assertEquals("BALANCE", db.queryForObject("SELECT channel FROM pay_record WHERE order_id=201", String.class));
        assertEquals("SUCCESS", db.queryForObject("SELECT status FROM pay_record WHERE order_id=201", String.class));
        assertEquals("CONSUMED", db.queryForObject("SELECT status FROM inventory_reservation WHERE order_item_id=2010", String.class));
        assertEquals(0, db.queryForObject("SELECT locked_qty FROM book_sku WHERE sku_id=5201", Integer.class));

        // 会员申请退款 → APPLIED；重复申请冲突；申请期间不可发货
        Map<String, Object> applied = (Map<String, Object>) memberOrders.applyRefund(USER, 201, new OrderController.RefundApplyReq(" 不想要了 ")).data();
        assertEquals("APPLIED", applied.get("status"));
        assertEquals("APPLIED", db.queryForObject("SELECT status FROM refund_record WHERE order_id=201", String.class));
        assertEquals("不想要了", db.queryForObject("SELECT reason FROM refund_record WHERE order_id=201", String.class));
        assertEquals("MEMBER", db.queryForObject("SELECT initiator FROM refund_record WHERE order_id=201", String.class));
        BusinessException dup = assertThrows(BusinessException.class,
                () -> memberOrders.applyRefund(USER, 201, new OrderController.RefundApplyReq("再次申请")));
        assertEquals(ErrorCode.CONFLICT, dup.code());

        List<Map<String, Object>> pendingReview = (List<Map<String, Object>>) admin.list(null, null, null, "APPLIED", 1, 20).data();
        assertEquals(1, pendingReview.size());
        assertEquals("201", pendingReview.get(0).get("id"));
        assertEquals("APPLIED", pendingReview.get(0).get("refundStatus"));

        Map<String, Object> memberDetail = (Map<String, Object>) memberOrders.detail(USER, 201).data();
        assertEquals("APPLIED", ((Map<?, ?>) memberDetail.get("refund")).get("status"));
        assertEquals("BALANCE", memberDetail.get("payChannel"));
        BusinessException shipBlocked = assertThrows(BusinessException.class,
                () -> admin.ship(ADMIN_USER, 201, new AdminTradeController.ShipReq("SF999")));
        assertTrue(shipBlocked.getMessage().contains("退款"), "存在退款申请时不可发货");

        Map<String, Object> adminDetail = (Map<String, Object>) admin.detail(201).data();
        assertEquals("不想要了", ((Map<?, ?>) adminDetail.get("refund")).get("reason"));

        // 管理员驳回 → REJECTED，余额与订单不变
        Map<String, Object> rejected = (Map<String, Object>) admin.refundReject(ADMIN_USER, 201,
                new AdminTradeController.RejectReq("请先联系客服确认")).data();
        assertEquals("REJECTED", rejected.get("status"));
        assertEquals("请先联系客服确认", db.queryForObject("SELECT remark FROM refund_record WHERE order_id=201", String.class));
        assertEquals("PAID", db.queryForObject("SELECT status FROM order_master WHERE id=201", String.class));
        assertEquals(0, new BigDecimal("24.50").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));

        // 会员重新申请 → 管理员同意退款：余额支付原路退回余额、未发货库存退回可售、订单取消
        Map<String, Object> reapplied = (Map<String, Object>) memberOrders.applyRefund(USER, 201, new OrderController.RefundApplyReq("确认不需要了")).data();
        assertEquals("APPLIED", reapplied.get("status"));
        Map<String, Object> approved = (Map<String, Object>) admin.refund(ADMIN_USER, 201).data();
        assertEquals("SUCCESS", approved.get("status"));
        assertEquals("SUCCESS", db.queryForObject("SELECT status FROM refund_record WHERE order_id=201", String.class));
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM order_master WHERE id=201", String.class));
        assertEquals(0, new BigDecimal("50.00").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=5201", Integer.class));
        assertEquals("RELEASED", db.queryForObject("SELECT status FROM inventory_reservation WHERE order_item_id=2010", String.class));
        Map<String, Object> refundLog = db.queryForMap("SELECT change_type,amount,ref_no FROM balance_log WHERE member_id=1 ORDER BY id DESC LIMIT 1");
        assertEquals("REFUND", refundLog.get("change_type"));
        assertEquals(0, new BigDecimal("25.50").compareTo((BigDecimal) refundLog.get("amount")));
        assertEquals(approved.get("refundNo"), refundLog.get("ref_no"));

        // 幂等：再次调用退款不会重复退回余额或库存
        Map<String, Object> again = (Map<String, Object>) admin.refund(ADMIN_USER, 201).data();
        assertEquals("SUCCESS", again.get("status"));
        assertEquals(0, new BigDecimal("50.00").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=5201", Integer.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void balancePayRejectsInsufficientAndSwitchesPendingWechatPayRecord() {
        // 余额不足：拒绝且不改订单/余额/支付单
        setBalance("20.00");
        createOrder(301, "CREATED", null, null, new BigDecimal("30.00"), false);
        BusinessException poor = assertThrows(BusinessException.class, () -> pay.payWithBalance(USER, 301));
        assertEquals(ErrorCode.CONFLICT, poor.code());
        assertTrue(poor.getMessage().contains("余额不足"));
        assertEquals("CREATED", db.queryForObject("SELECT status FROM order_master WHERE id=301", String.class));
        assertEquals(0, new BigDecimal("20.00").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM pay_record WHERE order_id=301", Integer.class));

        // 已发起微信支付（PAYING）后改用余额支付：复用同一支付单并切换为 BALANCE/SUCCESS
        setBalance("40.00");
        createOrder(302, "CREATED", "WECHAT", "PAYING", new BigDecimal("10.00"), false);
        Map<String, Object> out = (Map<String, Object>) payController.payWithBalance(USER, 302).data();
        assertEquals("BALANCE", out.get("channel"));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM pay_record WHERE order_id=302", Integer.class));
        assertEquals("BALANCE", db.queryForObject("SELECT channel FROM pay_record WHERE order_id=302", String.class));
        assertEquals("SUCCESS", db.queryForObject("SELECT status FROM pay_record WHERE order_id=302", String.class));
        assertEquals(0, new BigDecimal("30.00").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));
        assertEquals("PAID", db.queryForObject("SELECT status FROM order_master WHERE id=302", String.class));

        // 已支付订单不可再次余额支付；他人订单不可支付
        BusinessException paidAgain = assertThrows(BusinessException.class, () -> pay.payWithBalance(USER, 302));
        assertEquals(ErrorCode.CONFLICT, paidAgain.code());
        db.update("UPDATE order_master SET member_id=2 WHERE id=301");
        BusinessException foreign = assertThrows(BusinessException.class, () -> pay.payWithBalance(USER, 301));
        assertEquals(ErrorCode.MISSING, foreign.code());

        // 真实渠道下，已有进行中微信支付单且关单失败时拒绝切换为余额支付（避免重复扣款）
        wx.mock = false;
        createOrder(303, "CREATED", "WECHAT", "PAYING", new BigDecimal("5.00"), false);
        setBalance("40.00");
        StubWxPay failingClose = new StubWxPay() {
            @Override public boolean isMock() { return false; }
            @Override public void close(String payNo) { throw new BusinessException(ErrorCode.WECHAT, "close failed"); }
        };
        PayService realPay = new PayService(db, failingClose, events::add, new BizMetrics(new SimpleMeterRegistry()));
        BusinessException closeFail = assertThrows(BusinessException.class, () -> realPay.payWithBalance(USER, 303));
        assertEquals(ErrorCode.CONFLICT, closeFail.code());
        assertEquals("PAYING", db.queryForObject("SELECT status FROM pay_record WHERE order_id=303", String.class));
        assertEquals("CREATED", db.queryForObject("SELECT status FROM order_master WHERE id=303", String.class));
        assertEquals(0, new BigDecimal("40.00").compareTo(db.queryForObject("SELECT balance FROM member_balance WHERE member_id=1", BigDecimal.class)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void realChannelRefundProcessingIsCompensatedAndFailedRefundCanBeRetried() {
        wx.mock = false;
        // 订单 401：真实渠道退款受理 PROCESSING，回调丢失后由补偿任务查询成功
        createOrder(401, "PAID", "WECHAT", "SUCCESS", new BigDecimal("18.00"), true);
        wx.refundState = "PROCESSING";
        Map<String, Object> pending = (Map<String, Object>) admin.refund(ADMIN_USER, 401).data();
        assertEquals("PROCESSING", pending.get("status"));
        assertEquals(1, wx.refundCalls);
        assertEquals("PROCESSING", db.queryForObject("SELECT status FROM refund_record WHERE order_id=401", String.class));
        assertEquals("PAID", db.queryForObject("SELECT status FROM order_master WHERE id=401", String.class));

        // 尚未到重试时间：补偿跳过
        assertEquals(0, refundJob.compensatePending());
        assertEquals(0, wx.queryCalls);

        // 到期待查询且仍处理中：延后重试，状态不变
        due(401);
        wx.refundQueryState = "PROCESSING";
        assertEquals(0, refundJob.compensatePending());
        assertEquals(1, wx.queryCalls);
        assertEquals("PROCESSING", db.queryForObject("SELECT status FROM refund_record WHERE order_id=401", String.class));
        Timestamp nextCheck = db.queryForObject("SELECT next_check FROM refund_record WHERE order_id=401", Timestamp.class);
        assertNotNull(nextCheck);
        assertTrue(nextCheck.after(Timestamp.valueOf(LocalDateTime.now())), "处理中应延后重试");

        // 再次到期且渠道返回 SUCCESS：补偿成功，释放库存并取消未发货订单
        due(401);
        wx.refundQueryState = "SUCCESS";
        assertEquals(1, refundJob.compensatePending());
        assertEquals(2, wx.queryCalls);
        assertEquals("SUCCESS", db.queryForObject("SELECT status FROM refund_record WHERE order_id=401", String.class));
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM order_master WHERE id=401", String.class));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=5401", Integer.class));

        // 订单 402：渠道返回 CLOSED → 退款单 FAILED，订单仍 PAID；管理员可重新发起并成功
        createOrder(402, "PAID", "WECHAT", "SUCCESS", new BigDecimal("12.00"), true);
        wx.refundState = "PROCESSING";
        String oldRefundNo = (String) refunds.refund(402, ADMIN).get("refundNo");
        due(402);
        wx.refundQueryState = "CLOSED";
        assertEquals(0, refundJob.compensatePending());
        assertEquals("FAILED", db.queryForObject("SELECT status FROM refund_record WHERE order_id=402", String.class));
        assertEquals("PAID", db.queryForObject("SELECT status FROM order_master WHERE id=402", String.class));

        int callsBeforeRetry = wx.refundCalls;
        wx.refundState = "SUCCESS";
        Map<String, Object> retried = (Map<String, Object>) admin.refund(ADMIN_USER, 402).data();
        assertEquals("SUCCESS", retried.get("status"));
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM order_master WHERE id=402", String.class));
        assertEquals(callsBeforeRetry + 1, wx.refundCalls, "失败后重新发起应再次调用渠道退款");
        assertNotEquals(oldRefundNo, retried.get("refundNo"), "重新发起应更换退款单号");
    }

    private void pending(long id) {
        wx.mock = false;
        createOrder(id, "CREATED", "WECHAT", "PAYING", new BigDecimal("10.00"), false);
    }

    private WxPayService.ChannelResult success(long id) {
        return new WxPayService.ChannelResult("TRANSACTION.SUCCESS", "P" + id, "TP" + id, "SUCCESS", null, 1000L);
    }

    private void assertTrade(long id, String order, String payment, String inventory) {
        assertEquals(order, db.queryForObject("SELECT status FROM order_master WHERE id=?", String.class, id));
        assertEquals(payment, db.queryForObject("SELECT status FROM pay_record WHERE order_id=?", String.class, id));
        assertEquals(inventory, db.queryForObject("SELECT status FROM inventory_reservation WHERE order_item_id=?", String.class, id * 10));
    }

    @Test
    void cancelFindsPaidOrderAndCommitsPaymentBeforeReturningConflict() {
        pending(501);
        wx.tradeState = "SUCCESS";
        assertThrows(BusinessException.class, () -> memberOrders.cancel(USER, 501));
        assertTrade(501, "PAID", "SUCCESS", "CONSUMED");
        assertEquals(0, wx.closeCalls);
        assertEquals(true, pay.notify(success(501)).get("paid"));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE action='CONSUME'", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM refund_record", Integer.class));
    }

    @Test
    void closeFailurePreservesReservationAndDoesNotRollBackOtherExpiredOrders() {
        pending(502);
        createOrder(503, "CREATED", null, null, BigDecimal.TEN, false);
        db.update("UPDATE order_master SET expires_at=?", LocalDateTime.now().minusMinutes(1));
        wx.failClose = true;
        assertEquals(1, expiry.expireOrders(LocalDateTime.now()));
        assertTrade(502, "CREATED", "PAYING", "RESERVED");
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM order_master WHERE id=503", String.class));
        setBalance("30.00");
        assertThrows(BusinessException.class, () -> pay.payWithBalance(USER, 502));
        assertThrows(BusinessException.class, () -> pay.pay(USER, 502));
        wx.failClose = false;
        assertEquals(1, expiry.expireOrders(LocalDateTime.now()));
        assertEquals(2, wx.closeCalls);
        assertTrade(502, "CANCELLED", "CLOSED", "RELEASED");
    }

    @Test
    void expiryRequeriesIfPaymentWinsBetweenLookupAndClose() {
        pending(504);
        wx.closing = () -> wx.tradeState = "SUCCESS";
        wx.failClose = true;
        assertEquals(0, expiry.expireOrders(LocalDateTime.now().plusHours(1)));
        assertTrade(504, "PAID", "SUCCESS", "CONSUMED");
        assertEquals(1, wx.closeCalls);
    }

    @Test
    void reconcileMissingNotificationAndIgnoreDuplicateAfterNormalRefund() {
        wx.mock = false;
        createOrder(505, "CREATED", null, null, BigDecimal.TEN, false);
        String payNo = (String) pay.pay(USER, 505).get("payNo");
        assertEquals(payNo, pay.pay(USER, 505).get("payNo"));
        wx.tradeState = "SUCCESS";
        expiry.reconcilePayments(LocalDateTime.now().plusSeconds(40));
        assertTrade(505, "PAID", "SUCCESS", "CONSUMED");
        assertEquals("T" + payNo, db.queryForObject("SELECT transaction_no FROM pay_record", String.class));
        refunds.refund(505, ADMIN);
        pay.notify(wx.queryTradeState(payNo));
        assertEquals(1, wx.refundCalls);
        assertEquals("SUCCESS", db.queryForObject("SELECT status FROM refund_record", String.class));
        assertEquals(0, refundJob.compensatePending());
    }

    @Test
    void mockFailureCommitsClosedAndNewAttemptUsesNewNumber() {
        createOrder(506, "CREATED", "WECHAT", "PAYING", BigDecimal.TEN, false);
        assertThrows(BusinessException.class, () -> payController.notify("""
                {"payNo":"P506","success":false}
                """, Map.of()));
        assertTrade(506, "CREATED", "CLOSED", "RESERVED");
        String replacement = (String) pay.pay(USER, 506).get("payNo");
        assertNotEquals("P506", replacement);
        assertThrows(BusinessException.class, () -> pay.notify(success(506)));
        assertTrade(506, "CREATED", "PAYING", "RESERVED");
        pay.notify(new WxPayService.ChannelResult("MOCK", replacement, "txn", "SUCCESS", null, null));
        assertTrade(506, "PAID", "SUCCESS", "CONSUMED");
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM pay_record", Integer.class));
    }

    @Test
    void invalidAmountOrLostInventoryNeverCommitsSuccess() {
        pending(507);
        var wrong = new WxPayService.ChannelResult("TRANSACTION.SUCCESS", "P507", "TP507", "SUCCESS", null, 1001L);
        assertThrows(BusinessException.class, () -> pay.notify(wrong));
        assertTrade(507, "CREATED", "PAYING", "RESERVED");
        db.update("UPDATE book_sku SET locked_qty=0");
        assertThrows(BusinessException.class, () -> pay.notify(success(507)));
        assertTrade(507, "CREATED", "PAYING", "RESERVED");
    }

    @Test
    void latePaymentIsRefundedExactlyOnceWhenCancelAndNotifyOverlap() throws Exception {
        pending(508);
        var closing = new CountDownLatch(1);
        var callbackStarted = new CountDownLatch(1);
        wx.closing = () -> {
            closing.countDown();
            try {
                assertTrue(callbackStarted.await(3, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var cancel = pool.submit(() -> orders.cancel(USER, 508));
            assertTrue(closing.await(3, TimeUnit.SECONDS));
            var callback = pool.submit(() -> {
                callbackStarted.countDown();
                return pay.notify(success(508));
            });
            assertTrue(cancel.get(5, TimeUnit.SECONDS));
            assertEquals(false, callback.get(5, TimeUnit.SECONDS).get("paid"));
        } finally {
            pool.shutdownNow();
        }
        assertTrade(508, "CANCELLED", "SUCCESS", "RELEASED");
        pay.notify(success(508));
        assertEquals("REQUESTED", db.queryForObject("SELECT status FROM refund_record", String.class));
        wx.refundState = "PROCESSING";
        assertEquals(0, refundJob.compensatePending());
        assertEquals("PROCESSING", db.queryForObject("SELECT status FROM refund_record", String.class));
        var ack = new WxPayService.ChannelResult("REFUND.SUCCESS", "P508", "TP508", "SUCCESS", wx.lastRefundNo, null);
        refunds.handleNotify(ack);
        refunds.handleNotify(ack);
        pay.notify(success(508));
        assertEquals(0, refundJob.compensatePending());
        assertEquals(1, wx.refundCalls);
        assertEquals("SUCCESS", db.queryForObject("SELECT status FROM refund_record", String.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM inventory_event", Integer.class));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku", Integer.class));
    }

    @Test
    void pendingCloseRetainsStockAndLegacyCancelledOrderGetsRefundOnRedelivery() {
        pending(510);
        wx.tradeState = "USERPAYING";
        assertThrows(BusinessException.class, () -> memberOrders.cancel(USER, 510));
        assertTrade(510, "CREATED", "PAYING", "RESERVED");
        assertEquals(0, wx.closeCalls);
        wx.tradeState = "CLOSED";
        assertTrue(orders.cancel(USER, 510));
        assertTrade(510, "CANCELLED", "CLOSED", "RELEASED");
        // 旧版本已记录到账，但没有登记退款；通知重投时补建同一笔退款。
        db.update("UPDATE pay_record SET status='SUCCESS',transaction_no='TP510'");
        pay.notify(success(510));
        pay.notify(success(510));
        assertEquals(1, refundJob.compensatePending());
        assertEquals(1, wx.refundCalls);
        assertTrade(510, "CANCELLED", "SUCCESS", "RELEASED");
    }

    @Test
    void uncertainLateRefundQueriesBeforeRetryAndKeepsOriginalRefundNumber() {
        pending(509);
        assertTrue(orders.cancel(USER, 509));
        pay.notify(success(509));
        wx.failRefund = true;
        assertEquals(0, refundJob.compensatePending());
        String original = wx.lastRefundNo;
        assertNotNull(original);
        assertEquals("REQUESTED", db.queryForObject("SELECT status FROM refund_record", String.class));
        due(509);
        wx.refundQueryState = "NOT_FOUND";
        wx.failRefund = false;
        assertEquals(1, refundJob.compensatePending());
        assertEquals(1, wx.queryCalls);
        assertEquals(2, wx.refundCalls);
        assertEquals(original, wx.lastRefundNo);
        assertTrade(509, "CANCELLED", "SUCCESS", "RELEASED");
    }

    @Test
    void ordinaryTimeoutKeepsApprovedNumberAndQueriesBeforeAnyNewAttempt() {
        wx.mock = false;
        wx.failRefund = true;
        createOrder(601, "PAID", "WECHAT", "SUCCESS", BigDecimal.TEN, true);
        String original = (String) refunds.applyByMember(USER, 601, "申请退款").get("refundNo");
        assertEquals("REQUESTED", refunds.refund(601, ADMIN).get("status"));
        assertEquals(original, wx.lastRefundNo);
        assertEquals(1, registry.get("mall_refund_uncertain").counter().count());
        assertEquals(original, refunds.refund(601, ADMIN).get("refundNo"));
        assertEquals(1, wx.refundCalls);
        assertThrows(BusinessException.class, () -> refunds.applyByMember(USER, 601, "重复申请"));
        due(601);
        assertEquals(1, refundJob.compensatePending());
        assertEquals(1, wx.queryCalls);
        assertEquals(1, wx.refundCalls);
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku", Integer.class));
    }

    @Test
    void missingOrdinaryRefundResubmitsWithSameNumberAndAbnormalNeverReissues() {
        wx.mock = false;
        wx.failRefund = true;
        createOrder(602, "PAID", "WECHAT", "SUCCESS", BigDecimal.TEN, true);
        String original = (String) refunds.refund(602, ADMIN).get("refundNo");
        due(602);
        wx.failRefund = false;
        wx.refundQueryState = "NOT_FOUND";
        wx.refundState = "PROCESSING";
        assertEquals(0, refundJob.compensatePending());
        assertEquals(1, wx.queryCalls);
        assertEquals(2, wx.refundCalls);
        assertEquals(original, wx.lastRefundNo);
        refunds.handleNotify(new WxPayService.ChannelResult("REFUND.ABNORMAL", "P602", null,
                "ABNORMAL", original, null));
        assertEquals("PROCESSING", refunds.refund(602, ADMIN).get("status"));
        assertEquals(2, wx.refundCalls);
        assertEquals(2, db.queryForObject("SELECT stock_qty FROM book_sku", Integer.class));
    }

    @Test
    void callbackCanCommitWhileSubmissionIsBlockedAndStaleResponseCannotReopenIt() throws Exception {
        wx.mock = false;
        wx.refundState = "PROCESSING";
        createOrder(603, "PAID", "WECHAT", "SUCCESS", BigDecimal.TEN, true);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        wx.refundInFlight = () -> {
            started.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> refunds.refund(603, ADMIN));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            String original = wx.lastRefundNo;
            assertEquals(original, refunds.refund(603, ADMIN).get("refundNo"));
            assertFalse(refunds.compensateOne(603, original));
            var success = new WxPayService.ChannelResult("REFUND.SUCCESS", "P603", null, "SUCCESS", original, null);
            refunds.handleNotify(success);
            refunds.handleNotify(success);
            release.countDown();
            assertEquals("SUCCESS", pending.get(3, TimeUnit.SECONDS).get("status"));
            assertEquals(1, wx.refundCalls);
            assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku", Integer.class));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private void due(long orderId) {
        db.update("UPDATE refund_record SET next_check=? WHERE order_id=?",
                Timestamp.valueOf(LocalDateTime.now().minusSeconds(5)), orderId);
    }
}
