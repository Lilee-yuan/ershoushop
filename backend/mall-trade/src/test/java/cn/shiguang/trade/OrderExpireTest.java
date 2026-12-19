package cn.shiguang.trade;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BizMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 超时关单回归测试（H2 MySQL 模式，执行 OrderExpiryJob.expireOrders 真实 SQL）：
 * 修复前 expireOrders 先置 CLOSING 再调用仅匹配 CREATED 的 releaseOrder，订单会永久停留在 CLOSING。
 */
class OrderExpireTest {
    private JdbcTemplate db;
    private OrderExpiryJob job;
    private final List<Object> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:expire_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE order_master(id BIGINT PRIMARY KEY, order_no VARCHAR(32), status VARCHAR(16), expires_at TIMESTAMP)");
        db.execute("CREATE TABLE pay_record(id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id BIGINT, pay_no VARCHAR(64), channel VARCHAR(20), next_check TIMESTAMP, status VARCHAR(16))");
        db.execute("""
            CREATE TABLE order_item(id BIGINT PRIMARY KEY, order_id BIGINT, product_id BIGINT, product_type VARCHAR(16),
              sku_id BIGINT, item_code VARCHAR(64), title VARCHAR(160), image VARCHAR(512), unit_price DECIMAL(10,2), quantity INT)
            """);
        db.execute("CREATE TABLE inventory_reservation(id BIGINT AUTO_INCREMENT PRIMARY KEY, order_item_id BIGINT UNIQUE, quantity INT, status VARCHAR(16))");
        db.execute("CREATE TABLE book_sku(sku_id BIGINT PRIMARY KEY, product_id BIGINT, stock_qty INT, locked_qty INT)");
        db.execute("CREATE TABLE clothing_item(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, status VARCHAR(16), locked_order_item_id BIGINT)");
        db.execute("""
            CREATE TABLE inventory_event(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, sku_id BIGINT,
              source_type VARCHAR(32), source_line_id BIGINT, action VARCHAR(32), available_delta INT, locked_delta INT,
              UNIQUE(source_type, source_line_id, action))
            """);
        var metrics = new BizMetrics(new SimpleMeterRegistry());
        var payments = new PayService(db, new MockWxPayService(), events::add, metrics);
        var orders = new OrderService(db, events::add, metrics, payments);
        job = new OrderExpiryJob(orders, null, payments, db);
    }

    @Test
    void expiredOrderIsCancelledWithStockReleased() {
        db.update("INSERT INTO order_master(id,order_no,status,expires_at) VALUES(1,'O-EXPIRED','CREATED',?)",
                LocalDateTime.now().minusMinutes(5));
        db.update("""
            INSERT INTO order_item(id,order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity)
            VALUES(10,1,100,'BOOK',5001,NULL,'测试图书',NULL,12.00,1)
            """);
        db.update("INSERT INTO inventory_reservation(id,order_item_id,quantity,status) VALUES(20,10,1,'RESERVED')");
        db.update("INSERT INTO book_sku(sku_id,product_id,stock_qty,locked_qty) VALUES(5001,100,2,1)");
        db.update("INSERT INTO pay_record(id,order_id,pay_no,channel,status) VALUES(30,1,'P1','WECHAT','PAYING')");

        int closed = job.expireOrders(LocalDateTime.now());

        assertEquals(1, closed);
        assertEquals("CANCELLED", db.queryForObject("SELECT status FROM order_master WHERE id=1", String.class));
        assertEquals("RELEASED", db.queryForObject("SELECT status FROM inventory_reservation WHERE id=20", String.class));
        assertEquals("CLOSED", db.queryForObject("SELECT status FROM pay_record WHERE id=30", String.class));
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=5001", Integer.class));
        assertEquals(0, db.queryForObject("SELECT locked_qty FROM book_sku WHERE sku_id=5001", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE action='RELEASE' AND source_line_id=10", Integer.class));
        assertFalse(events.isEmpty(), "库存释放应发布产品变更事件以触发缓存失效");
    }

    @Test
    void unexpiredOrderIsUntouched() {
        db.update("INSERT INTO order_master(id,order_no,status,expires_at) VALUES(2,'O-ACTIVE','CREATED',?)",
                LocalDateTime.now().plusMinutes(5));
        assertEquals(0, job.expireOrders(LocalDateTime.now()));
        assertEquals("CREATED", db.queryForObject("SELECT status FROM order_master WHERE id=2", String.class));
    }
}
