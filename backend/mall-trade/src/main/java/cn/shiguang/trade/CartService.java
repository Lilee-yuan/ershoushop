package cn.shiguang.trade;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 购物车：加购、改数量、勾选、删除、金额合计。
 * 图书按 SKU（ISBN×品相）加购，服装单件数量恒为 1 且同商品唯一。
 * 金额仅供展示，下单时以数据库价格重新核算。
 */
@Service
class CartService {
    private final JdbcTemplate db;

    CartService(JdbcTemplate db) { this.db = db; }

    /** 购物车条目（列表返回）。 */
    record Item(String id, String productId, String type, String skuId, String title,
                String image, String price, int quantity, boolean selected, boolean soldOut) {}

    // ---------- 加购 ----------

    @Transactional
    void add(Identity user, long productId, Long skuId, int quantity) {
        if (quantity < 1) throw new BusinessException(ErrorCode.INVALID);
        // 商品必须在售、未删除。
        List<Map<String, Object>> p = db.queryForList(
            "SELECT id,product_type,title,main_image FROM product WHERE id=? AND status='ON_SALE' AND deleted=FALSE",
            productId);
        if (p.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Map<String, Object> prod = p.get(0);
        String type = String.valueOf(prod.get("product_type"));

        if ("BOOK".equals(type)) {
            if (skuId == null) throw new BusinessException(ErrorCode.INVALID);
            addBook(user.id(), productId, skuId, quantity);
        } else { // CLOTHING
            if (quantity != 1) throw new BusinessException(ErrorCode.INVALID);
            addClothing(user.id(), productId);
        }
    }

    private void addBook(long memberId, long productId, long skuId, int quantity) {
        // 校验 SKU 属于该商品且可售。
        var sku = db.queryForList(
            "SELECT sku_id,sale_price,stock_qty FROM book_sku WHERE product_id=? AND sku_id=?",
            productId, skuId);
        if (sku.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        int stock = ((Number) sku.get(0).get("stock_qty")).intValue();
        if (stock <= 0) throw new BusinessException(ErrorCode.CONFLICT); // 库存不足

        // 幂等：同一会员+商品+SKU 唯一，重复加购累加数量。
        // MySQL ON DUPLICATE KEY UPDATE 命中已有行时 affected rows 为 2（发生变化）或 0（值未变），
        // 不能要求返回值恒为 1，否则同一会员重复加购会误判为失败。
        db.update("""
            INSERT INTO cart_item(member_id,product_id,product_type,sku_id,quantity,selected)
            VALUES(?,?,'BOOK',?,?,TRUE)
            ON DUPLICATE KEY UPDATE quantity=quantity+VALUES(quantity), selected=TRUE
            """, memberId, productId, skuId, quantity);
    }

    private void addClothing(long memberId, long productId) {
        // 校验单件在库。
        var item = db.queryForList(
            "SELECT id FROM clothing_item WHERE product_id=? AND status='IN_STOCK'", productId);
        if (item.isEmpty()) throw new BusinessException(ErrorCode.CONFLICT); // 非在库

        // 服装购物车：spec_key=0（sku_id 为空），UNIQUE(member_id,product_id,0) 保证同商品唯一。
        // 同上：重复加购命中已有行时 affected rows 可能为 0/2。
        db.update("""
            INSERT INTO cart_item(member_id,product_id,product_type,sku_id,quantity,selected)
            VALUES(?,?,'CLOTHING',NULL,1,TRUE)
            ON DUPLICATE KEY UPDATE selected=TRUE
            """, memberId, productId);
    }

    // ---------- 列表 ----------

    List<Item> list(Identity user) {
        return items(CartSnapshot.load(db, user.id(), false));
    }

    Map<String, Object> checkout(Identity user) {
        var cart = CartSnapshot.load(db, user.id(), true).available();
        return Map.of("items", items(cart), "summary", summary(cart), "checkoutToken", cart.checkoutToken());
    }

    private List<Item> items(CartSnapshot cart) {
        return cart.lines().stream()
                .map(line -> new Item(Long.toString(line.id()), Long.toString(line.productId()), line.type(),
                        Objects.toString(line.skuId(), null), line.title(), line.image(),
                        line.price() == null ? null : line.price().toPlainString(), line.quantity(),
                        line.selected(), line.soldOut()))
                .toList();
    }

    // ---------- 修改 / 删除 ----------

    @Transactional
    void update(Identity user, long cartItemId, Integer quantity, Boolean selected) {
        // 部分更新：quantity 与 selected 至少传一项，缺省字段不改动。
        if (quantity == null && selected == null) throw new BusinessException(ErrorCode.INVALID);
        if (quantity != null && quantity < 1) throw new BusinessException(ErrorCode.INVALID);

        // 服装单件数量恒为 1，拒绝改数量。
        if (quantity != null && quantity != 1) {
            var rows = db.queryForList(
                "SELECT product_type FROM cart_item WHERE id=? AND member_id=?", cartItemId, user.id());
            if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
            if ("CLOTHING".equals(String.valueOf(rows.get(0).get("product_type"))))
                throw new BusinessException(ErrorCode.INVALID);
        }

        StringBuilder sql = new StringBuilder("UPDATE cart_item SET ");
        List<Object> args = new ArrayList<>();
        if (quantity != null) { sql.append("quantity=?"); args.add(quantity); }
        if (selected != null) {
            if (!args.isEmpty()) sql.append(", ");
            sql.append("selected=?"); args.add(selected);
        }
        sql.append(" WHERE id=? AND member_id=?");
        args.add(cartItemId); args.add(user.id());
        int n = db.update(sql.toString(), args.toArray());
        if (n != 1) throw new BusinessException(ErrorCode.MISSING);
    }

    @Transactional
    void delete(Identity user, long cartItemId) {
        int n = db.update("DELETE FROM cart_item WHERE id=? AND member_id=?", cartItemId, user.id());
        if (n != 1) throw new BusinessException(ErrorCode.MISSING);
    }

    /** 批量勾选/取消勾选：仅更新属于当前会员的条目，其他会员或已不存在的 id 自动忽略。 */
    @Transactional
    int updateSelection(Identity user, List<Long> ids, boolean selected) {
        List<Long> clean = requireIds(ids);
        List<Object> args = new ArrayList<>();
        args.add(selected);
        args.add(user.id());
        args.addAll(clean);
        String marks = clean.stream().map(x -> "?").collect(Collectors.joining(","));
        return db.update("UPDATE cart_item SET selected=? WHERE member_id=? AND id IN (" + marks + ")", args.toArray());
    }

    /** 批量删除：仅删除属于当前会员的条目。 */
    @Transactional
    int deleteBatch(Identity user, List<Long> ids) {
        List<Long> clean = requireIds(ids);
        List<Object> args = new ArrayList<>();
        args.add(user.id());
        args.addAll(clean);
        String marks = clean.stream().map(x -> "?").collect(Collectors.joining(","));
        return db.update("DELETE FROM cart_item WHERE member_id=? AND id IN (" + marks + ")", args.toArray());
    }

    private List<Long> requireIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new BusinessException(ErrorCode.INVALID);
        Set<Long> seen = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id == null || id <= 0) throw new BusinessException(ErrorCode.INVALID);
            seen.add(id);
        }
        if (seen.size() > 200) throw new BusinessException(ErrorCode.INVALID);
        return new ArrayList<>(seen);
    }

    // ---------- 勾选金额合计 ----------

    Map<String, Object> summary(Identity user) {
        return summary(CartSnapshot.load(db, user.id(), true));
    }

    private Map<String, Object> summary(CartSnapshot cart) {
        int count = (int) cart.lines().stream().filter(line -> !line.soldOut()).count();
        String amount = cart.total().toPlainString();
        return Map.of("itemCount", count, "goodsAmount", amount, "freight", "0", "totalAmount", amount);
    }
}
