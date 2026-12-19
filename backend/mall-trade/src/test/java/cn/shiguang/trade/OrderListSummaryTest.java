package cn.shiguang.trade;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.Identity;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 订单列表商品摘要回归测试（H2 MySQL 模式，执行 OrderService.list 真实 SQL）：
 * 列表响应需批量附带每单 items 摘要与 itemCount，且无商品的订单返回空列表而非 null。
 */
class OrderListSummaryTest {
    private JdbcTemplate db;
    private OrderService service;
    private final List<Object> events = new ArrayList<>();
    private final Identity user = new Identity(1L, "MEMBER", "sid-test");

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:orderlist_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("""
            CREATE TABLE order_master(id BIGINT PRIMARY KEY, order_no VARCHAR(32), member_id BIGINT, status VARCHAR(16),
              total_amount DECIMAL(10,2), created_at TIMESTAMP, expires_at TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE order_item(id BIGINT PRIMARY KEY, order_id BIGINT, product_id BIGINT, product_type VARCHAR(16),
              sku_id BIGINT, item_code VARCHAR(64), title VARCHAR(160), image VARCHAR(512), unit_price DECIMAL(10,2), quantity INT)
            """);
        service = new OrderService(db, events::add, new BizMetrics(new SimpleMeterRegistry()), null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listAttachesItemsAndItemCount() {
        db.update("INSERT INTO order_master(id,order_no,member_id,status,total_amount,created_at) VALUES(10,'O-10',1,'PAID',71.00,CURRENT_TIMESTAMP)");
        db.update("INSERT INTO order_master(id,order_no,member_id,status,total_amount,created_at,expires_at) VALUES(11,'O-11',1,'CREATED',15.00,CURRENT_TIMESTAMP,TIMESTAMP '2026-12-17 12:30:00')");
        db.update("INSERT INTO order_item(id,order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity) VALUES(100,10,7,'BOOK',1,NULL,'山谷来信','/api/file/abc',12.00,2)");
        db.update("INSERT INTO order_item(id,order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity) VALUES(101,10,8,'CLOTHING',NULL,'C-1','棉质白衬衫','/api/file/def',39.00,1)");
        db.update("INSERT INTO order_item(id,order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity) VALUES(102,11,2,'BOOK',3,NULL,'雨后街巷',NULL,15.00,1)");
        // 他人订单不应出现在列表中
        db.update("INSERT INTO order_master(id,order_no,member_id,status,total_amount,created_at) VALUES(12,'O-12',2,'PAID',10.00,CURRENT_TIMESTAMP)");
        db.update("INSERT INTO order_item(id,order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity) VALUES(103,12,7,'BOOK',1,NULL,'别人的书',NULL,10.00,1)");

        List<Map<String, Object>> rows = service.list(user, null, null, 1, 20);

        assertEquals(2, rows.size(), "仅返回当前会员订单");
        Map<String, Object> first = rows.get(0);
        assertEquals("11", first.get("id"));
        assertNotNull(first.get("expiresAt"), "列表应返回支付截止时间，供待支付倒计时使用");
        assertEquals(1, ((List<?>) first.get("items")).size(), "订单 11 应有 1 条商品摘要");
        assertEquals(1, first.get("itemCount"));
        assertNotNull(first.get("items"));

        Map<String, Object> second = rows.get(1);
        assertEquals("10", second.get("id"));
        List<Map<String, Object>> items = (List<Map<String, Object>>) second.get("items");
        assertEquals(2, items.size());
        assertEquals(3, second.get("itemCount"), "itemCount 为商品件数合计");
        assertEquals("山谷来信", items.get(0).get("title"));
        assertEquals("/api/file/abc", items.get(0).get("image"));
        assertEquals("BOOK", items.get(0).get("type"));
        assertEquals(2, ((Number) items.get(0).get("quantity")).intValue());

        // 游标分页仅返回 id 更小的订单
        List<Map<String, Object>> cursorRows = service.list(user, null, 11L, 1, 20);
        assertEquals(1, cursorRows.size());
        assertEquals("10", cursorRows.get(0).get("id"));
    }

    @Test
    void orderWithoutItemsReturnsEmptyList() {
        db.update("INSERT INTO order_master(id,order_no,member_id,status,total_amount,created_at) VALUES(20,'O-20',1,'CANCELLED',0.00,CURRENT_TIMESTAMP)");
        List<Map<String, Object>> rows = service.list(user, null, null, 1, 20);
        assertEquals(1, rows.size());
        assertNotNull(rows.get(0).get("items"));
        assertTrue(((List<?>) rows.get(0).get("items")).isEmpty());
        assertEquals(0, rows.get(0).get("itemCount"));
    }
}
