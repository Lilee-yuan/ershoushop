package cn.shiguang.product;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 阶段十五：会员收藏、浏览足迹与相似推荐（H2 MySQL 模式，最小表结构）。
 * 覆盖：收藏/取消收藏幂等、会员隔离、已下架/已删除商品展示、分页、足迹去重累加与清空、推荐同分类优先与售罄过滤。
 */
class MemberEngagementTest {
    private static final Identity M1 = new Identity(1L, "MEMBER", "s1");
    private static final Identity M2 = new Identity(2L, "MEMBER", "s2");

    private JdbcTemplate db;
    private MemberEngagementService service;
    private ProductService products;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:fav_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa", "");
        db = new JdbcTemplate(ds);
        ddl();
        seed();
        ObjectProvider<MeterRegistry> meters = new ObjectProvider<>() {
            @Override public MeterRegistry getObject() { return null; }
            @Override public MeterRegistry getObject(Object... args) { return null; }
        };
        CacheService cache = new CacheService(null, meters, false, 0.1, 10.0, 1800L, 10);
        products = new ProductService(db, cache);
        service = new MemberEngagementService(db, products);
    }

    private void ddl() {
        db.execute("""
            CREATE TABLE product(id BIGINT PRIMARY KEY, product_type VARCHAR(16), title VARCHAR(160),
              sub_title VARCHAR(255), main_image VARCHAR(512), sale_price DECIMAL(10,2),
              market_price DECIMAL(10,2), stock_mode VARCHAR(12), sales_count INT DEFAULT 0,
              published_at TIMESTAMP, category_id BIGINT, status VARCHAR(16), deleted BOOLEAN DEFAULT FALSE)
            """);
        db.execute("""
            CREATE TABLE book_sku(sku_id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT,
              grade VARCHAR(16), sale_price DECIMAL(10,2), stock_qty INT, locked_qty INT DEFAULT 0)
            """);
        db.execute("""
            CREATE TABLE clothing_item(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, status VARCHAR(16))
            """);
        db.execute("""
            CREATE TABLE member_favorite(member_id BIGINT NOT NULL, product_id BIGINT NOT NULL,
              created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (member_id, product_id))
            """);
        db.execute("""
            CREATE TABLE browse_history(member_id BIGINT NOT NULL, product_id BIGINT NOT NULL,
              viewed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), view_count INT NOT NULL DEFAULT 1,
              PRIMARY KEY (member_id, product_id))
            """);
    }

    private void seed() {
        addProduct(101, "BOOK", "山谷来信", 1, "ON_SALE", 20, 2, 0);
        addProduct(102, "BOOK", "雨后街巷", 1, "ON_SALE", 30, 0, 0); // 图书无库存
        addProduct(103, "CLOTHING", "棉质白衬衫", 2, "ON_SALE", 55, 0, 0);
        db.update("INSERT INTO clothing_item(product_id,status) VALUES(103,'IN_STOCK')");
        addProduct(104, "BOOK", "晚风书店", 2, "ON_SALE", 35, 1, 0);
        addProduct(105, "BOOK", "已下架旧书", 1, "OFF_SHELF", 18, 3, 0);
        addProduct(106, "BOOK", "已删除旧书", 1, "ON_SALE", 10, 2, 1);
    }

    private void addProduct(long id, String type, String title, long cat, String status,
                            int price, int stock, int deleted) {
        db.update("""
            INSERT INTO product(id,product_type,title,sub_title,main_image,sale_price,market_price,
              stock_mode,sales_count,published_at,category_id,status,deleted)
            VALUES(?,?,?,NULL,NULL,?,NULL,'QTY',0,CURRENT_TIMESTAMP,?,?,?)
            """, id, type, title, price, cat, status, deleted == 1);
        if ("BOOK".equals(type)) {
            db.update("INSERT INTO book_sku(product_id,grade,sale_price,stock_qty) VALUES(?, 'GOOD', ?, ?)",
                    id, price, stock);
        }
    }

    @Test
    void favoriteLifecycleIsIdempotentAndMemberScoped() {
        assertFalse((Boolean) service.favoriteStatus(M1, 101).get("favorited"));
        assertEquals(true, service.addFavorite(M1, 101).get("favorited"));
        assertEquals(true, service.addFavorite(M1, 101).get("favorited"), "重复收藏保持幂等");
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM member_favorite WHERE member_id=1", Integer.class));
        assertFalse((Boolean) service.favoriteStatus(M2, 101).get("favorited"), "会员之间的收藏互不可见");

        MemberEngagementService.Page<MemberEngagementService.FavoriteView> page = service.favorites(M1, 1, 20);
        assertEquals(1, page.total());
        var item = page.items().get(0);
        assertEquals("101", item.id());
        assertEquals("山谷来信", item.title());
        assertEquals("20.00", item.price());
        assertFalse(item.soldOut());
        assertTrue(item.available());
        assertNotNull(item.favoritedAt());
        assertEquals(0, service.favorites(M2, 1, 20).total());

        // 已下架商品仍可收藏并在列表标记不可购买；已删除/不存在商品拒绝收藏
        service.addFavorite(M1, 105);
        var offShelf = service.favorites(M1, 1, 20).items().stream()
                .filter(x -> x.id().equals("105")).findFirst().orElseThrow();
        assertFalse(offShelf.available());
        assertEquals(ErrorCode.MISSING, assertThrows(BusinessException.class, () -> service.addFavorite(M1, 106)).code());
        assertEquals(ErrorCode.MISSING, assertThrows(BusinessException.class, () -> service.addFavorite(M1, 999)).code());

        assertEquals(false, service.removeFavorite(M1, 101).get("favorited"));
        assertEquals(false, service.removeFavorite(M1, 101).get("favorited"), "重复取消保持幂等");
        assertEquals(1, service.favorites(M1, 1, 20).total());
    }

    @Test
    void favoritesPaginateOrderAndHideDeletedProducts() {
        service.addFavorite(M1, 101);
        service.addFavorite(M1, 102);
        service.addFavorite(M1, 103);
        setFavoriteTime(M1, 101, LocalDateTime.of(2026, 12, 17, 10, 0));
        setFavoriteTime(M1, 102, LocalDateTime.of(2026, 12, 17, 11, 0));
        setFavoriteTime(M1, 103, LocalDateTime.of(2026, 12, 17, 12, 0));

        var first = service.favorites(M1, 1, 2);
        assertEquals(3, first.total());
        assertEquals(List.of("103", "102"), first.items().stream().map(MemberEngagementService.FavoriteView::id).toList());
        var second = service.favorites(M1, 2, 2);
        assertEquals(List.of("101"), second.items().stream().map(MemberEngagementService.FavoriteView::id).toList());

        db.update("UPDATE product SET deleted=TRUE WHERE id=102");
        var afterDelete = service.favorites(M1, 1, 20);
        assertEquals(2, afterDelete.total());
        assertTrue(afterDelete.items().stream().noneMatch(x -> x.id().equals("102")));
    }

    @Test
    void historyAggregatesViewsAndClearsPerMember() {
        service.recordView(M1, 101);
        service.recordView(M1, 101);
        service.recordView(M1, 102);
        assertEquals(2, db.queryForObject(
                "SELECT view_count FROM browse_history WHERE member_id=1 AND product_id=101", Integer.class));
        assertEquals(2, db.queryForObject(
                "SELECT COUNT(*) FROM browse_history WHERE member_id=1", Integer.class));
        setHistoryTime(M1, 101, LocalDateTime.of(2026, 12, 17, 9, 0));
        setHistoryTime(M1, 102, LocalDateTime.of(2026, 12, 17, 10, 30));

        var page = service.history(M1, 1, 20);
        assertEquals(2, page.total());
        assertEquals(List.of("102", "101"), page.items().stream().map(MemberEngagementService.HistoryView::id).toList());
        var newest = page.items().get(0);
        assertEquals(1, newest.viewCount());
        assertEquals("30.00", newest.price());
        assertTrue(newest.available());
        assertEquals(2, page.items().get(1).viewCount());
        assertNotNull(newest.viewedAt());
        assertEquals(0, service.history(M2, 1, 20).total());

        // 单条移除、清空互不影响其他会员，商品标记删除后列表过滤
        service.recordView(M2, 101);
        assertEquals(true, service.removeHistory(M1, 102).get("removed"));
        assertEquals(false, service.removeHistory(M1, 102).get("removed"));
        assertEquals(1, service.history(M1, 1, 20).total());
        assertEquals(1, service.history(M2, 1, 20).total());

        db.update("UPDATE product SET deleted=TRUE WHERE id=101");
        assertEquals(0, service.history(M1, 1, 20).total());
        assertEquals(1, ((Number) service.clearHistory(M1).get("cleared")).intValue());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM browse_history WHERE member_id=2", Integer.class));

        assertEquals(ErrorCode.MISSING, assertThrows(BusinessException.class, () -> service.recordView(M1, 106)).code());
    }

    @Test
    void recommendationsPreferSameCategoryAvailableAndSkipSoldOut() {
        // 201 为当前商品（分类 1）；追加候选，验证同分类优先、销量排序、售罄/下架/删除/自身排除、最多 6 个
        addProduct(201, "BOOK", "当前商品", 1, "ON_SALE", 25, 2, 0);
        addProduct(202, "BOOK", "同类低销量", 1, "ON_SALE", 22, 2, 0);
        addProduct(203, "BOOK", "同类高销量", 1, "ON_SALE", 28, 2, 0);
        addProduct(204, "BOOK", "同类售罄", 1, "ON_SALE", 26, 0, 0);
        db.update("UPDATE product SET sales_count=5 WHERE id=202");
        db.update("UPDATE product SET sales_count=9 WHERE id=203");
        db.update("UPDATE product SET sales_count=1 WHERE id=101");
        db.update("UPDATE product SET sales_count=200 WHERE id=104");
        // 补足候选超过 6 个可用
        addProduct(207, "BOOK", "同类第4本", 1, "ON_SALE", 21, 1, 0);
        addProduct(208, "BOOK", "同类第5本", 1, "ON_SALE", 19, 1, 0);
        addProduct(209, "BOOK", "同类第6本", 1, "ON_SALE", 17, 1, 0);
        addProduct(210, "BOOK", "同类第7本", 1, "ON_SALE", 15, 1, 0);

        List<ProductService.Goods> recs = products.recommendations(201);
        assertEquals(6, recs.size());
        assertTrue(recs.stream().noneMatch(g -> g.id().equals("201")));
        assertTrue(recs.stream().noneMatch(g -> g.id().equals("102")), "无库存图书应过滤");
        assertTrue(recs.stream().noneMatch(g -> g.id().equals("105")), "下架商品应过滤");
        assertTrue(recs.stream().noneMatch(g -> g.id().equals("106")), "已删除商品应过滤");
        // 同分类优先，第一页结果按销量降序：203(9), 202(5)，其余同类按 id/发布时间
        assertEquals("203", recs.get(0).id());
        assertEquals("202", recs.get(1).id());
        // 只有 1 条候选时也能返回空列表不报错
        assertEquals(ErrorCode.MISSING, assertThrows(BusinessException.class,
                () -> products.recommendations(999)).code());
    }

    private void setFavoriteTime(Identity user, long productId, LocalDateTime time) {
        db.update("UPDATE member_favorite SET created_at=? WHERE member_id=? AND product_id=?",
                Timestamp.valueOf(time), user.id(), productId);
    }

    private void setHistoryTime(Identity user, long productId, LocalDateTime time) {
        db.update("UPDATE browse_history SET viewed_at=? WHERE member_id=? AND product_id=?",
                Timestamp.valueOf(time), user.id(), productId);
    }
}
