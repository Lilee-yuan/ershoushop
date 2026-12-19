package cn.shiguang.trade;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** 同一次查询提供展示、结算和生成订单行所需的数据。只有库存条件更新成功才能成交。 */
record CartSnapshot(List<Line> lines) {
    record Line(long id, long productId, String type, Long skuId, int quantity, boolean selected,
                String title, String image, BigDecimal price, String itemCode, boolean soldOut) {
        BigDecimal subtotal() {
            return price.multiply(BigDecimal.valueOf(quantity));
        }
    }

    static final String QUERY = """
        SELECT c.id,c.product_id,c.product_type,c.sku_id,c.quantity,c.selected,p.title,p.main_image,
               CASE WHEN c.product_type='BOOK' THEN s.sale_price ELSE p.sale_price END AS price,
               i.item_code,
               CASE WHEN p.status<>'ON_SALE' THEN TRUE
                    WHEN c.product_type='BOOK' THEN COALESCE(s.stock_qty,0)<=0
                    ELSE i.id IS NULL OR i.status<>'IN_STOCK' END AS sold_out
        FROM cart_item c
        JOIN product p ON p.id=c.product_id
        LEFT JOIN book_sku s ON s.product_id=c.product_id AND s.sku_id=c.sku_id
        LEFT JOIN clothing_item i ON i.product_id=c.product_id AND c.product_type='CLOTHING'
        WHERE c.member_id=? AND p.deleted=FALSE
        """;

    static final String LIST_ORDER = " ORDER BY c.id DESC";

    static CartSnapshot load(JdbcTemplate db, long memberId, boolean selectedOnly) {
        // 保持旧版 request_hash 的拼接顺序，同时保证所有结算请求按固定顺序修改库存。
        String suffix = selectedOnly
                ? " AND c.selected=TRUE ORDER BY (c.product_type='CLOTHING'),c.product_id,c.sku_id"
                : LIST_ORDER;
        return new CartSnapshot(db.query(QUERY + suffix, (rs, row) -> new Line(
                rs.getLong("id"), rs.getLong("product_id"), rs.getString("product_type"),
                rs.getObject("sku_id", Long.class), rs.getInt("quantity"), rs.getBoolean("selected"),
                rs.getString("title"), rs.getString("main_image"), rs.getBigDecimal("price"),
                rs.getString("item_code"), rs.getBoolean("sold_out")), memberId));
    }

    CartSnapshot available() {
        return new CartSnapshot(lines.stream().filter(line -> !line.soldOut()).toList());
    }

    // 确认页与下单共用同一排序。逐行纳入价格，避免两种商品一涨一跌而总价未变。
    String checkoutToken() {
        var source = new StringBuilder("checkout-v1");
        for (var line : lines) {
            source.append('|').append(line.id()).append(':').append(line.productId())
                    .append(':').append(line.skuId()).append(':').append(line.quantity())
                    .append(':').append(line.price().toPlainString());
        }
        return digest(source.toString());
    }

    static String confirmedHash(String token, long addressId) {
        return digest(token + "|" + addressId);
    }

    BigDecimal total() {
        return lines.stream().filter(line -> !line.soldOut()).map(Line::subtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    String requestHash(BigDecimal amount) {
        var source = new StringBuilder();
        for (var line : lines) {
            if (line.soldOut() || line.price() == null) {
                throw new BusinessException(ErrorCode.CONFLICT, "勾选商品已售罄或下架，请刷新购物车");
            }
            source.append('|').append(line.type()).append(':').append(line.productId())
                    .append(':').append(line.skuId()).append(':').append(line.quantity());
        }
        source.append("|$").append(amount.toPlainString());
        return digest(source.toString());
    }

    private static String digest(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
