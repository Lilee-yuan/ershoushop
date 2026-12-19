package cn.shiguang.trade;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 购物车批量勾选/批量删除回归测试（H2 MySQL 模式）：
 * 只影响当前会员自己的条目，其他会员或不存在的 id 自动忽略；非法参数拒绝。
 */
class CartBatchTest {
    private JdbcTemplate db;
    private CartService service;
    private final Identity owner = new Identity(1L, "MEMBER", "sid-owner");
    private final Identity other = new Identity(2L, "MEMBER", "sid-other");

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:cartbatch_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("""
            CREATE TABLE cart_item(id BIGINT PRIMARY KEY, member_id BIGINT, product_id BIGINT,
              product_type VARCHAR(16), sku_id BIGINT, quantity INT, selected BOOLEAN)
            """);
        service = new CartService(db);
        insert(1, 1, 10, false);
        insert(2, 1, 11, false);
        insert(3, 1, 12, false);
        insert(4, 2, 13, false);
    }

    private void insert(long id, long memberId, long productId, boolean selected) {
        db.update("INSERT INTO cart_item(id,member_id,product_id,product_type,sku_id,quantity,selected) VALUES(?,?,?,'BOOK',?,2,?)",
                id, memberId, productId, productId, selected);
    }

    private boolean selected(long id) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT selected FROM cart_item WHERE id=?", Boolean.class, id));
    }

    private long count() {
        Long n = db.queryForObject("SELECT COUNT(*) FROM cart_item", Long.class);
        return n == null ? 0 : n;
    }

    @Test
    void updateSelectionOnlyTouchesOwnItemsAndIgnoresMissingIds() {
        int changed = service.updateSelection(owner, List.of(1L, 2L, 2L, 4L, 999L), true);
        assertEquals(2, changed);
        assertTrue(selected(1));
        assertTrue(selected(2));
        assertFalse(selected(3), "未在 ids 中的本人条目不变");
        assertFalse(selected(4), "其他会员的条目不受影响");

        int cleared = service.updateSelection(owner, List.of(1L, 4L), false);
        assertEquals(1, cleared);
        assertFalse(selected(1));
        assertTrue(selected(2));
        assertFalse(selected(4));
    }

    @Test
    void deleteBatchOnlyDeletesOwnItems() {
        int removed = service.deleteBatch(owner, List.of(1L, 3L, 4L, 999L));
        assertEquals(2, removed);
        assertEquals(2, count());
        assertNotNull(db.queryForObject("SELECT id FROM cart_item WHERE id=2", Long.class));
        assertEquals(List.of(4L), db.queryForList("SELECT id FROM cart_item WHERE member_id=2", Long.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM cart_item WHERE id=1", Long.class).intValue());
    }

    @Test
    void invalidBatchArgumentsAreRejected() {
        assertInvalid(() -> service.updateSelection(owner, null, true));
        assertInvalid(() -> service.updateSelection(owner, List.of(), true));
        assertInvalid(() -> service.deleteBatch(owner, null));
        assertInvalid(() -> service.deleteBatch(owner, Arrays.asList(1L, null)));
        assertInvalid(() -> service.updateSelection(owner, List.of(0L), true));
        assertInvalid(() -> service.deleteBatch(owner, List.of(-3L)));

        List<Long> tooMany = new ArrayList<>();
        for (long i = 1; i <= 201; i++) tooMany.add(i);
        assertInvalid(() -> service.updateSelection(owner, tooMany, true));
        assertInvalid(() -> service.deleteBatch(owner, tooMany));
        assertEquals(4, count(), "非法请求不修改任何数据");
    }

    private void assertInvalid(Runnable action) {
        BusinessException ex = assertThrows(BusinessException.class, action::run);
        assertEquals(ErrorCode.INVALID, ex.code());
    }
}
