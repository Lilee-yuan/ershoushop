package cn.shiguang.trade;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.ai.StockCostLedger;
import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.JdbcJobLock;
import cn.shiguang.product.CacheInvalidator;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Collection;
import java.util.ArrayList;
import java.util.Set;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.IntFunction;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** 显式选择此 IT 才会运行。固定连接本机专用库，跑真实迁移、Spring 事务和 InnoDB 锁，不清库。 */
@SpringJUnitConfig(CheckoutMySqlIT.Config.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class CheckoutMySqlIT {
    @Configuration
    @EnableTransactionManagement
    @Import({CartService.class, OrderService.class, PayService.class, MockWxPayService.class,
            RefundService.class, CacheInvalidator.class, JdbcJobLock.class, StockCostLedger.class})
    static class Config {
        @Bean(destroyMethod = "close")
        HikariDataSource dataSource() {
            int port = Integer.parseInt(System.getenv().getOrDefault("MALL_IT_PORT", "23386"));
            var ds = new HikariDataSource();
            ds.setJdbcUrl("jdbc:mysql://127.0.0.1:" + port + "/mall_checkout_it"
                    + "?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=3000&socketTimeout=15000");
            ds.setUsername("mall_it");
            ds.setPassword(Objects.requireNonNull(System.getenv("MALL_IT_PASSWORD"), "请设置专用库 MALL_IT_PASSWORD"));
            ds.setConnectionTimeout(6000);
            return ds;
        }

        @Bean JdbcTemplate jdbc(DataSource ds) {
            Flyway.configure().dataSource(ds).cleanDisabled(true).load().migrate();
            return new JdbcTemplate(ds);
        }
        @Bean DataSourceTransactionManager transactions(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean SimpleMeterRegistry registry() { return new SimpleMeterRegistry(); }
        @Bean BizMetrics metrics(SimpleMeterRegistry registry) { return new BizMetrics(registry); }
        @Bean TradeNotify notifyService(JdbcTemplate db) { return new TradeNotify(db, (a, b, c, d) -> {}); }
        @Bean TestCache cache() { return new TestCache(); }
    }

    // Redis 是故障注入边界，事件持久化、事务同步与跨实例租约使用真实 InnoDB。
    static class TestCache extends CacheService {
        final Set<String> unavailable = ConcurrentHashMap.newKeySet();
        final Set<String> delivered = ConcurrentHashMap.newKeySet();

        TestCache() { super(null, null, false, 0, 10, 1800, 10); }

        @Override public void evictAndBump(Collection<String> keys, String namespace) {
            if (keys.stream().anyMatch(unavailable::contains)) throw new IllegalStateException("test offline");
            delivered.addAll(keys);
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired CartService carts;
    @Autowired RefundService refunds;
    @Autowired TestCache cache;
    @Autowired CacheInvalidator outbox;
    @Autowired SimpleMeterRegistry meters;
    @Autowired OrderService orders;
    @Autowired PayService payments;
    @Autowired DataSourceTransactionManager transactions;

    @Test
    void cartReadCountIsConstantForOneAndFiftyRows() {
        Identity user = buyer();
        for (int n = 1; n <= 50; n++) {
            long product = book(2);
            carts.add(user, product, product, 1);
            if (n == 1 || n == 50) checkReads(user, n);
        }
    }

    private void checkReads(Identity user, int count) {
        // 同一物理连接上的会话计数，避免统计其他线程、连接池和 Flyway 的查询。
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            long start = selects();
            assertEquals(count, carts.list(user).size());
            long listed = selects();
            var summary = carts.summary(user);
            long summed = selects();
            assertEquals(summary, carts.checkout(user).get("summary"));
            assertEquals(1, selects() - summed, "确认页 SELECT 次数");
            assertEquals(1, listed - start, "购物车列表 SELECT 次数");
            assertEquals(1, summed - listed, "购物车汇总 SELECT 次数");
            assertEquals(count, summary.get("itemCount"));
            assertEquals(count * 10 + ".00", summary.get("totalAmount"));
            if (count == 50 && "true".equals(System.getenv("MALL_IT_PLAN"))) {
                CheckoutReadProbe.run(db, carts, user);
            }
        });
    }

    @Test
    void confirmedCheckoutKeepsUnavailableLinesAndReplaysAfterCartChanges() throws Exception {
        var user = buyer();
        long sold = book(1), available = book(2);
        carts.add(user, sold, sold, 1);
        carts.add(user, available, available, 2);
        db.update("UPDATE book_sku SET stock_qty=0 WHERE sku_id=?", sold);
        var confirmation = carts.checkout(user);
        String token = (String) confirmation.get("checkoutToken");
        assertEquals(1, ((List<?>) confirmation.get("items")).size());
        var results = race(8, i -> orders.place(user, "confirmed", user.id(), token).get("orderId"));
        assertEquals(1, results.stream().distinct().count());
        assertEquals(1, countOrders(user));
        assertEquals(1, carts.list(user).size());
        assertTrue(carts.list(user).get(0).soldOut());
        db.update("UPDATE book_sku SET stock_qty=1 WHERE sku_id=?", sold);
        assertEquals(results.get(0), orders.place(user, "confirmed", user.id(), token).get("orderId"));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> orders.place(user, "confirmed", user.id() + 1, token)).code());
        assertEquals(1, carts.list(user).size());
    }

    @Test
    void confirmationRejectsPriceSwapEvenWhenTotalDidNotChange() {
        var user = buyer();
        long a = book(2), b = book(2);
        carts.add(user, a, a, 1);
        carts.add(user, b, b, 1);
        var before = carts.checkout(user);
        db.update("UPDATE book_sku SET sale_price=IF(sku_id=?,9,11) WHERE sku_id IN (?,?)", a, a, b);
        assertEquals(before.get("summary"), carts.checkout(user).get("summary"));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> orders.place(user, "price", user.id(), (String) before.get("checkoutToken"))).code());
        assertEquals(0, countOrders(user));
        assertEquals(2, carts.list(user).size());
    }

    private long selects() {
        return db.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (rs, i) -> rs.getLong(2));
    }

    @Test
    void eightIdenticalRequestsReserveOnceAndChangedCartConflicts() throws Exception {
        var user = buyer();
        long book = book(10);
        carts.add(user, book, book, 2);
        var results = race(8, i -> place(user, "same-key"));
        assertEquals(1, results.stream().distinct().count());
        assertEquals(1, countOrders(user));
        assertEquals(2, db.queryForObject("SELECT locked_qty FROM book_sku WHERE sku_id=?", Integer.class, book));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE product_id=? AND action='RESERVE'",
                Integer.class, book));
        carts.add(user, book, book, 1);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class, () -> place(user, "same-key")).code());
        assertEquals(1, carts.list(user).size());
    }

    @Test
    void distinctRequestKeysCannotSpendTheSameCartTwice() throws Exception {
        var user = buyer();
        long product = book(20);
        carts.add(user, product, product, 1);
        var results = race(8, i -> tryPlace(user, "different-" + i, ErrorCode.INVALID));
        assertEquals(1, results.stream().filter(Objects::nonNull).count());
        assertEquals(1, countOrders(user));
        assertEquals(19, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=?", Integer.class, product));
    }

    @Test
    void eightBuyersCompeteForOneCopy() throws Exception {
        long product = book(1);
        List<Identity> buyers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            var user = buyer();
            buyers.add(user);
            carts.add(user, product, product, 1);
        }
        var results = race(8, i -> tryPlace(buyers.get(i), "last-copy", ErrorCode.CONFLICT));
        assertEquals(1, results.stream().filter(Objects::nonNull).count());
        assertEquals(1, buyers.stream().mapToInt(this::countOrders).sum());
        assertEquals(7, db.queryForObject("SELECT COUNT(*) FROM cart_item WHERE product_id=?", Integer.class, product));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM book_sku WHERE sku_id=? AND stock_qty=0 AND locked_qty=1",
                Integer.class, product));
    }

    @Test
    void clothingHasOneOwnerAndCancelRestoresAvailability() throws Exception {
        long coat = product("CLOTHING", "UNIQUE");
        db.update("INSERT INTO clothing_item(product_id,item_code,status) VALUES(?,?,'IN_STOCK')", coat, "coat-" + coat);
        List<Identity> users = List.of(buyer(), buyer());
        users.forEach(user -> carts.add(user, coat, null, 1));
        var ids = race(2, i -> tryPlace(users.get(i), "coat", ErrorCode.CONFLICT));
        assertEquals(1, ids.stream().filter(Objects::nonNull).count());
        int winner = ids.get(0) != null ? 0 : 1;
        assertTrue(carts.list(users.get(1 - winner)).get(0).soldOut());
        assertTrue(orders.cancel(users.get(winner), ids.get(winner)));
        assertFalse(carts.list(users.get(1 - winner)).get(0).soldOut());
    }

    @Test
    void duplicateCallbacksConsumeOneReservation() throws Exception {
        var user = buyer();
        long product = book(1);
        carts.add(user, product, product, 1);
        long id = place(user, "pay");
        String payNo = (String) payments.pay(user, id).get("payNo");
        var result = new WxPayService.ChannelResult("MOCK", payNo, "T" + payNo, "SUCCESS", null, null);
        assertTrue(race(8, i -> payments.notify(result).get("paid")).stream().allMatch(Boolean.TRUE::equals));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE product_id=? AND action='CONSUME'",
                Integer.class, product));
        assertEquals(0, db.queryForObject("SELECT locked_qty FROM book_sku WHERE sku_id=?", Integer.class, product));
    }

    @Test
    void eightRefundApprovalsRestoreEachFifoBatchExactlyOnce() throws Exception {
        var sale = twoBatchSale();
        var user = sale.user();
        long id = sale.orderId();
        Object original = refunds.applyByMember(user, id, "整单退款").get("refundNo");
        assertTrue(race(8, i -> refunds.refund(id, sale.admin()).get("refundNo")).stream().allMatch(original::equals));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE product_id=? AND action='RETURN'",
                Integer.class, sale.product()));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=?", Integer.class, sale.product()));
        assertEquals(List.of(1, 2), remaining(sale.product()));
    }

    @Test
    void invalidSecondBatchRollsBackCostCorrectionToSavepointWithoutLosingRefund() {
        var sale = twoBatchSale();
        // 模拟历史批次被误改。第二笔恢复会越界，第一笔也不应部分生效。
        db.update("UPDATE price_cost_batch SET qty_remaining=qty_in WHERE product_id=? AND qty_in=2", sale.product());
        assertEquals("SUCCESS", refunds.refund(sale.orderId(), sale.admin()).get("status"));
        assertEquals(List.of(0, 2), remaining(sale.product()));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=?", Integer.class, sale.product()));
    }

    private record Sale(Identity user, long orderId, long product, long admin) {}

    private Sale twoBatchSale() {
        var user = buyer();
        long product = book(3);
        long admin = nextId();
        db.update("INSERT INTO admin_account(id,username,password_hash,role_code,enabled) VALUES(?,?,?,'ADMIN',FALSE)",
                admin, "it-" + admin, "disabled");
        db.update("""
            INSERT INTO price_cost_batch(product_id,sku_id,source_type,inbound_date,qty_in,qty_remaining,unit_cost)
            VALUES(?,?,'MANUAL','2025-01-01',1,1,3.00),(?,?,'MANUAL','2025-02-01',2,2,4.00)
            """, product, product, product, product);
        carts.add(user, product, product, 2);
        long id = place(user, "approve");
        String payNo = (String) payments.pay(user, id).get("payNo");
        payments.notify(new WxPayService.ChannelResult("MOCK", payNo, "T" + payNo, "SUCCESS", null, null));
        assertEquals(List.of(0, 1), remaining(product));
        return new Sale(user, id, product, admin);
    }

    private List<Integer> remaining(long product) {
        return db.queryForList("SELECT qty_remaining FROM price_cost_batch WHERE product_id=? ORDER BY inbound_date,id",
                Integer.class, product);
    }

    @Test
    void rollbackRemovesBusinessWriteAndOutboxAndSkipsBothRedisAndCounters() {
        var user = buyer();
        long product = book(1);
        carts.add(user, product, product, 1);
        double before = meters.get("mall_orders").counter().count();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            place(user, "abort");
            assertEquals("PENDING", eventStatus(product));
            assertFalse(cache.delivered.contains("detail:" + product));
            tx.setRollbackOnly();
        });
        assertEquals(0, countOrders(user));
        assertNull(eventStatus(product));
        assertFalse(cache.delivered.contains("detail:" + product));
        assertEquals(before, meters.get("mall_orders").counter().count());
        assertEquals(1, carts.list(user).size());
    }

    @Test
    void cacheFailureCanBeRetriedFromDatabaseAfterCommit() throws Exception {
        var user = buyer();
        long product = book(1);
        carts.add(user, product, product, 1);
        String key = "detail:" + product;
        cache.unavailable.add(key);
        place(user, "offline");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while ("PENDING".equals(eventStatus(product)) && System.nanoTime() < deadline) Thread.sleep(20);
        assertEquals("FAILED", eventStatus(product));
        assertEquals(1, countOrders(user));
        cache.unavailable.remove(key);
        db.update("UPDATE cache_invalidation_event SET next_retry_at=NULL WHERE product_id=?", product);
        outbox.retryPending();
        assertEquals("DONE", eventStatus(product));
        assertTrue(cache.delivered.contains(key));
        assertEquals(2, db.queryForObject("SELECT attempts FROM cache_invalidation_event WHERE product_id=?",
                Integer.class, product));
    }

    private String eventStatus(long productId) {
        return db.queryForObject("SELECT MAX(status) FROM cache_invalidation_event WHERE product_id=?",
                String.class, productId);
    }

    private <T> List<T> race(int participants, IntFunction<T> task) throws Exception {
        var pool = Executors.newFixedThreadPool(participants);
        var start = new CyclicBarrier(participants);
        List<Future<T>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < participants; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return task.apply(index);
                }));
            }
            List<T> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private Long tryPlace(Identity user, String key, ErrorCode expected) {
        try {
            return place(user, key);
        } catch (BusinessException e) {
            assertEquals(expected, e.code());
            return null;
        }
    }

    private long place(Identity user, String key) {
        return Long.parseLong((String) orders.place(user, key, user.id()).get("orderId"));
    }

    private int countOrders(Identity user) {
        return db.queryForObject("SELECT COUNT(*) FROM order_master WHERE member_id=?", Integer.class, user.id());
    }

    private long nextId() {
        return ThreadLocalRandom.current().nextLong(1_000_000_000_000L, 9_999_999_999_999L);
    }

    private Identity buyer() {
        long id = nextId();
        db.update("INSERT INTO member(id,appid,openid) VALUES(?,'it',?)", id, "user-" + id);
        db.update("""
            INSERT INTO member_address(id,member_id,recipient,phone,region,detail)
            VALUES(?,?,'测试收件人','00000000000','测试区','测试路')
            """, id, id);
        return new Identity(id, "MEMBER", "it-" + id);
    }

    private long product(String type, String mode) {
        long id = nextId();
        db.update("INSERT INTO category(id,name,category_code) VALUES(?,'测试',?)", id, "category-" + id);
        db.update("""
            INSERT INTO product(id,product_code,product_type,title,category_id,sale_price,stock_mode,status,source)
            VALUES(?,?,?,'测试商品',?,29.00,?,'ON_SALE','MANUAL')
            """, id, "it-" + id, type, id, mode);
        return id;
    }

    private long book(int copies) {
        long id = product("BOOK", "QTY");
        String isbn = Long.toString(id);
        db.update("INSERT INTO book_isbn_master(isbn,title,source) VALUES(?,'测试图书','MANUAL')", isbn);
        db.update("INSERT INTO book_product(product_id,isbn) VALUES(?,?)", id, isbn);
        db.update("""
            INSERT INTO book_sku(sku_id,product_id,isbn,grade,sale_price,stock_qty)
            VALUES(?,?,?,'GOOD',10.00,?)
            """, id, id, isbn, copies);
        return id;
    }
}
