package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 评价晒单：确认收货（COMPLETED）后对订单整体评价一次（一单一评）。
 *  - 提交：校验订单本人且已完结，星级/相符度/实拍图落库，评价图复用站内文件服务（/api/file/xxx）；
 *  - 公开查询：昵称脱敏展示；match_level 三档相符度按商品聚合，供 AI 定价引擎回哺成色系数（数据飞轮）。
 */
@Service
class ReviewService {
    private static final Set<String> MATCH_LEVELS = Set.of("MATCH", "GOOD", "MISMATCH");
    private static final int MAX_IMAGES = 6;

    private final JdbcTemplate db;

    ReviewService(JdbcTemplate db) { this.db = db; }

    /** 提交评价：订单必须为本人所有、状态 COMPLETED，且未评价过。 */
    @Transactional
    Map<String, Object> submit(Identity user, long orderId, int rating, String content,
                               List<String> images, String matchLevel) {
        if (rating < 1 || rating > 5) throw new BusinessException(ErrorCode.INVALID);
        if (content == null || content.isBlank()) throw new BusinessException(ErrorCode.INVALID);
        String text = content.trim();
        if (text.length() > 500) throw new BusinessException(ErrorCode.INVALID);
        if (matchLevel == null || !MATCH_LEVELS.contains(matchLevel))
            throw new BusinessException(ErrorCode.INVALID);
        List<String> imgs = new ArrayList<>();
        if (images != null) {
            for (String p : images) {
                if (p == null) continue;
                if (!p.matches("/api/file/[0-9a-f]{32}"))
                    throw new BusinessException(ErrorCode.INVALID);
                imgs.add(p);
                if (imgs.size() > MAX_IMAGES) throw new BusinessException(ErrorCode.INVALID);
            }
        }

        var orders = db.queryForList(
                "SELECT id,member_id,status FROM order_master WHERE id=?", orderId);
        if (orders.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var o = orders.get(0);
        if (((Number) o.get("member_id")).longValue() != user.id())
            throw new BusinessException(ErrorCode.FORBIDDEN);
        if (!"COMPLETED".equals(o.get("status")))
            throw new BusinessException(ErrorCode.CONFLICT);
        // 一单一评：取首个订单行商品作为评价主体（CLOTHING 单品单件；BOOK 多本亦按订单整体晒单）
        Long productId = db.queryForObject(
                "SELECT product_id FROM order_item WHERE order_id=? ORDER BY id LIMIT 1",
                Long.class, orderId);
        if (productId == null) throw new BusinessException(ErrorCode.MISSING);

        try {
            db.update("""
                    INSERT INTO product_review(order_id,member_id,product_id,rating,content,images,match_level)
                    VALUES(?,?,?,?,?,?,?)
                    """, orderId, user.id(), productId, rating, text,
                    Json.mapper.writeValueAsString(imgs), matchLevel);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.CONFLICT);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INTERNAL);
        }
        return orderReview(user, orderId);
    }

    /** 会员查看自己订单的评价（提交后回显、防重复提交判断）。 */
    Map<String, Object> orderReview(Identity user, long orderId) {
        var rows = db.queryForList("""
                SELECT r.id,r.order_id,r.product_id,r.rating,r.content,r.images,r.match_level,r.created_at,
                       p.title AS product_title,p.main_image AS product_image
                FROM product_review r JOIN product p ON p.id=r.product_id
                WHERE r.order_id=? AND r.member_id=?
                """, orderId, user.id());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        return toView(rows.get(0), null);
    }

    /** 商品公开评价分页 + 统计（均分/条数/相符率），匿名可读。 */
    Map<String, Object> productReviews(long productId, int page, int size) {
        long total = count(productId);
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT r.id,r.order_id,r.rating,r.content,r.images,r.match_level,r.created_at,
                       m.nickname AS nickname
                FROM product_review r LEFT JOIN member m ON m.id=r.member_id
                WHERE r.product_id=?
                ORDER BY r.id DESC LIMIT ? OFFSET ?
                """, productId, size, (page - 1) * size);
        List<Map<String, Object>> items = new ArrayList<>();
        for (var r : rows) items.add(toView(r, (String) r.get("nickname")));

        Map<String, Object> summary = db.queryForMap("""
                SELECT COUNT(*) AS cnt, COALESCE(AVG(rating),0) AS avg_rating,
                       COALESCE(SUM(match_level<>'MISMATCH')/COUNT(*),0) AS match_rate
                FROM product_review WHERE product_id=?
                """, productId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        out.put("summary", Map.of(
                "count", total,
                "avgRating", Math.round(((Number) summary.get("avg_rating")).doubleValue() * 10) / 10.0,
                "matchRate", Math.round(((Number) summary.get("match_rate")).doubleValue() * 100)));
        return out;
    }

    private long count(long productId) {
        return db.queryForObject("SELECT COUNT(*) FROM product_review WHERE product_id=?",
                Long.class, productId);
    }

    /** 行转视图：images JSON 数组解析；昵称脱敏（首字 + **）。 */
    private Map<String, Object> toView(Map<String, Object> r, String nickname) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(r.get("id")));
        out.put("orderId", String.valueOf(r.get("order_id")));
        Object pid = r.get("product_id");
        if (pid != null) {
            out.put("productId", String.valueOf(pid));
            out.put("productTitle", r.get("product_title"));
            out.put("productImage", r.get("product_image"));
        }
        out.put("rating", r.get("rating"));
        out.put("content", r.get("content"));
        try {
            out.put("images", Json.mapper.readValue(String.valueOf(r.get("images")), List.class));
        } catch (Exception e) {
            out.put("images", List.of());
        }
        out.put("matchLevel", r.get("match_level"));
        out.put("createdAt", r.get("created_at"));
        out.put("nickname", mask(nickname));
        return out;
    }

    private String mask(String nickname) {
        if (nickname == null || nickname.isBlank()) return "匿名买家";
        String n = nickname.trim();
        return n.length() <= 1 ? n + "**" : n.substring(0, 1) + "**";
    }
}
