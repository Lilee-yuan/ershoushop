package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会员收藏与浏览足迹：所有读写以当前登录会员为隔离维度。
 *  - 收藏：同会员同商品幂等新增/删除；列表保留已下架商品并标记 available=false，便于用户自行清理；
 *  - 足迹：同会员同商品只保留一条，重复浏览刷新时间并累加次数；支持单条移除与清空；
 *  - 商品卡片复用 ProductService.goods 的最低价/库存/售罄口径，避免展示价与商品列表不一致。
 */
@Service
class MemberEngagementService {
    private final JdbcTemplate db;
    private final ProductService products;

    MemberEngagementService(JdbcTemplate db, ProductService products) {
        this.db = db;
        this.products = products;
    }

    record FavoriteView(String id, String type, String title, String subTitle, String mainImage,
                        String price, String marketPrice, boolean soldOut, boolean available,
                        Object favoritedAt) {}

    record HistoryView(String id, String type, String title, String subTitle, String mainImage,
                       String price, String marketPrice, boolean soldOut, boolean available,
                       Object viewedAt, int viewCount) {}

    record Page<T>(List<T> items, long total, int page, int size) {}

    // ---------- 收藏 ----------

    Map<String, Object> favoriteStatus(Identity user, long productId) {
        Integer count = db.queryForObject(
                "SELECT COUNT(*) FROM member_favorite WHERE member_id=? AND product_id=?",
                Integer.class, user.id(), productId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("favorited", count != null && count > 0);
        return out;
    }

    @Transactional
    Map<String, Object> addFavorite(Identity user, long productId) {
        requireProduct(productId);
        try {
            db.update("INSERT INTO member_favorite(member_id,product_id) VALUES(?,?)", user.id(), productId);
        } catch (DuplicateKeyException ignored) {
            // 重复收藏保持幂等
        }
        return favoriteStatus(user, productId);
    }

    @Transactional
    Map<String, Object> removeFavorite(Identity user, long productId) {
        db.update("DELETE FROM member_favorite WHERE member_id=? AND product_id=?", user.id(), productId);
        return favoriteStatus(user, productId);
    }

    Page<FavoriteView> favorites(Identity user, int page, int size) {
        long total = count(db.queryForObject(
                "SELECT COUNT(*) FROM member_favorite f JOIN product p ON p.id=f.product_id "
                        + "WHERE f.member_id=? AND p.deleted=FALSE", Long.class, user.id()));
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT f.product_id,f.created_at FROM member_favorite f JOIN product p ON p.id=f.product_id "
                        + "WHERE f.member_id=? AND p.deleted=FALSE "
                        + "ORDER BY f.created_at DESC, f.product_id DESC LIMIT ? OFFSET ?",
                user.id(), size, (page - 1) * size);
        List<Long> ids = new ArrayList<>();
        for (var r : rows) ids.add(((Number) r.get("product_id")).longValue());
        Map<Long, ProductService.Goods> cards = cardMap(ids);
        Map<Long, Boolean> available = availableMap(ids);
        List<FavoriteView> items = new ArrayList<>();
        for (var r : rows) {
            long pid = ((Number) r.get("product_id")).longValue();
            ProductService.Goods g = cards.get(pid);
            if (g == null) continue;
            items.add(new FavoriteView(g.id(), g.type(), g.title(), g.subTitle(), g.mainImage(),
                    g.price(), g.marketPrice(), g.soldOut(), available.getOrDefault(pid, false),
                    r.get("created_at")));
        }
        return new Page<>(items, total, page, size);
    }

    // ---------- 浏览足迹 ----------

    @Transactional
    Map<String, Object> recordView(Identity user, long productId) {
        requireProduct(productId);
        LocalDateTime now = LocalDateTime.now();
        int updated = db.update(
                "UPDATE browse_history SET viewed_at=?, view_count=view_count+1 WHERE member_id=? AND product_id=?",
                now, user.id(), productId);
        if (updated == 0) {
            try {
                db.update("INSERT INTO browse_history(member_id,product_id,viewed_at,view_count) VALUES(?,?,?,1)",
                        user.id(), productId, now);
            } catch (DuplicateKeyException e) {
                // 并发首次浏览：改走更新，保证累加不丢
                db.update("UPDATE browse_history SET viewed_at=?, view_count=view_count+1 WHERE member_id=? AND product_id=?",
                        now, user.id(), productId);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("viewedAt", now);
        return out;
    }

    Page<HistoryView> history(Identity user, int page, int size) {
        long total = count(db.queryForObject(
                "SELECT COUNT(*) FROM browse_history h JOIN product p ON p.id=h.product_id "
                        + "WHERE h.member_id=? AND p.deleted=FALSE", Long.class, user.id()));
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT h.product_id,h.viewed_at,h.view_count FROM browse_history h JOIN product p ON p.id=h.product_id "
                        + "WHERE h.member_id=? AND p.deleted=FALSE "
                        + "ORDER BY h.viewed_at DESC, h.product_id DESC LIMIT ? OFFSET ?",
                user.id(), size, (page - 1) * size);
        List<Long> ids = new ArrayList<>();
        for (var r : rows) ids.add(((Number) r.get("product_id")).longValue());
        Map<Long, ProductService.Goods> cards = cardMap(ids);
        Map<Long, Boolean> available = availableMap(ids);
        List<HistoryView> items = new ArrayList<>();
        for (var r : rows) {
            long pid = ((Number) r.get("product_id")).longValue();
            ProductService.Goods g = cards.get(pid);
            if (g == null) continue;
            items.add(new HistoryView(g.id(), g.type(), g.title(), g.subTitle(), g.mainImage(),
                    g.price(), g.marketPrice(), g.soldOut(), available.getOrDefault(pid, false),
                    r.get("viewed_at"), ((Number) r.get("view_count")).intValue()));
        }
        return new Page<>(items, total, page, size);
    }

    @Transactional
    Map<String, Object> removeHistory(Identity user, long productId) {
        int removed = db.update("DELETE FROM browse_history WHERE member_id=? AND product_id=?",
                user.id(), productId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("removed", removed > 0);
        return out;
    }

    @Transactional
    Map<String, Object> clearHistory(Identity user) {
        int cleared = db.update("DELETE FROM browse_history WHERE member_id=?", user.id());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cleared", cleared);
        return out;
    }

    // ---------- 内部工具 ----------

    private void requireProduct(long productId) {
        Integer count = db.queryForObject(
                "SELECT COUNT(*) FROM product WHERE id=? AND deleted=FALSE", Integer.class, productId);
        if (count == null || count == 0) throw new BusinessException(ErrorCode.MISSING);
    }

    private Map<Long, ProductService.Goods> cardMap(List<Long> ids) {
        Map<Long, ProductService.Goods> map = new HashMap<>();
        if (ids.isEmpty()) return map;
        for (ProductService.Goods g : products.goods(ids)) {
            map.put(Long.parseLong(g.id()), g);
        }
        return map;
    }

    private Map<Long, Boolean> availableMap(List<Long> ids) {
        Map<Long, Boolean> map = new HashMap<>();
        if (ids.isEmpty()) return map;
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) in.append(',');
            in.append('?');
        }
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id,status FROM product WHERE id IN (" + in + ")", ids.toArray());
        for (var r : rows) {
            long id = ((Number) r.get("id")).longValue();
            map.put(id, "ON_SALE".equals(String.valueOf(r.get("status"))));
        }
        return map;
    }

    private static long count(Long v) {
        return v == null ? 0L : v;
    }
}
