package cn.shiguang.trade;

import cn.shiguang.common.BizLogger;
import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import cn.shiguang.common.ProductChangedEvent;
import cn.shiguang.common.StockReturnedEvent;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 下单：从勾选购物车生成订单，事务内完成库存扣减（图书数量扣减、服装状态锁定）。
 * 核心约束：
 *  - 库存变更全部走数据库条件 UPDATE（先改后查受影响行数），禁止先查后改；
 *  - 金额以服务端数据库价格为准，客户端不参与定价；
 *  - 幂等键 member_id + request_key 唯一，同键同内容返回原单；
 *  - 按固定顺序锁库存（先图书按 product_id、sku_id，再服装按 product_id），避免死锁。
 */
@Service
class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private final JdbcTemplate db;
    private final ApplicationEventPublisher events;
    private final BizMetrics metrics;
    private final PayService payments;

    OrderService(JdbcTemplate db, ApplicationEventPublisher events, BizMetrics metrics, PayService payments) {
        this.db = db;
        this.events = events;
        this.metrics = metrics;
        this.payments = payments;
    }

    // ---------- 下单 ----------

    @Transactional
    Map<String, Object> place(Identity user, String requestKey, long addressId) {
        return place(user, requestKey, addressId, null);
    }

    @Transactional
    Map<String, Object> place(Identity user, String requestKey, long addressId, String checkoutToken) {
        if (checkoutToken != null && !checkoutToken.matches("[a-f0-9]{64}"))
            throw new BusinessException(ErrorCode.INVALID);
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 64)
            throw new BusinessException(ErrorCode.INVALID);

        // 必须在第一次一致性读之前锁定勾选行。后到的请求等待前一笔提交，不能再用旧购物车下单。
        db.queryForList("SELECT id FROM cart_item WHERE member_id=? AND selected=TRUE FOR UPDATE",
                Long.class, user.id());

        // 幂等优先：同会员同键先回查原单。购物车清空后的网络重试也能拿到同一单，
        // 购物车仍可核算时校验内容一致性，同键不同内容视为冲突。
        var existing = db.queryForList(
            "SELECT id,order_no,status,request_hash,total_amount FROM order_master WHERE member_id=? AND request_key=?",
            user.id(), requestKey);
        if (checkoutToken != null && !existing.isEmpty()) {
            return replay(existing.get(0), CartSnapshot.confirmedHash(checkoutToken, addressId));
        }

        // 收货地址快照（必须本人地址）。
        var addr = db.queryForList(
            "SELECT recipient,phone,region,detail FROM member_address WHERE id=? AND member_id=?",
            addressId, user.id());
        if (addr.isEmpty()) throw new BusinessException(ErrorCode.INVALID);
        Map<String, Object> a = addr.get(0);

        var cart = CartSnapshot.load(db, user.id(), true);
        if (checkoutToken != null) {
            cart = cart.available();
            if (!checkoutToken.equals(cart.checkoutToken())) {
                throw new BusinessException(ErrorCode.CONFLICT, "商品、库存或价格已变动，请刷新并重新确认");
            }
        }
        if (cart.lines().isEmpty()) {
            if (!existing.isEmpty()) return existingOrder(existing.get(0), "已存在相同请求的订单");
            throw new BusinessException(ErrorCode.INVALID, "没有可结算的商品");
        }
        BigDecimal goodsAmount = cart.total();
        String requestHash = checkoutToken == null ? cart.requestHash(goodsAmount)
                : CartSnapshot.confirmedHash(checkoutToken, addressId);
        if (!existing.isEmpty()) return replay(existing.get(0), requestHash);

        BigDecimal freight = BigDecimal.ZERO; // 本阶段固定 0，留扩展字段

        // 生成订单。
        String orderNo = orderNo();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expiresAt = now.plusMinutes(30);

        // 地址快照 JSON。
        String addressSnapshot;
        try {
            addressSnapshot = Json.mapper.writeValueAsString(a);
        } catch (Exception e) { throw new BusinessException(ErrorCode.INTERNAL); }

        KeyHolder key = new GeneratedKeyHolder();
        final String fOrderNo = orderNo;
        final String fRequestKey = requestKey;
        final String fRequestHash = requestHash;
        final String fAddressSnapshot = addressSnapshot;
        final BigDecimal fGoodsAmount = goodsAmount;
        final BigDecimal fTotalAmount = goodsAmount.add(freight);
        final LocalDateTime fExpiresAt = expiresAt;
        final long fMemberId = user.id();
        try {
            db.update(con -> {
                var ps = con.prepareStatement("""
                    INSERT INTO order_master(order_no,member_id,request_key,request_hash,goods_amount,freight,total_amount,status,address_snapshot,expires_at)
                    VALUES(?,?,?,?,?,?,?,'CREATED',?,?)
                    """, java.sql.Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, fOrderNo);
                ps.setLong(2, fMemberId);
                ps.setString(3, fRequestKey);
                ps.setString(4, fRequestHash);
                ps.setBigDecimal(5, fGoodsAmount);
                ps.setBigDecimal(6, freight);
                ps.setBigDecimal(7, fTotalAmount);
                ps.setString(8, fAddressSnapshot);
                ps.setObject(9, fExpiresAt);
                return ps;
            }, key);
        } catch (org.springframework.dao.DuplicateKeyException dup) {
            // 唯一键兜底。使用当前读看见已提交的赢家，同键不同内容仍须拒绝。
            var winner = db.queryForList(
                "SELECT id,order_no,status,request_hash,total_amount FROM order_master WHERE member_id=? AND request_key=? FOR UPDATE",
                user.id(), requestKey);
            if (!winner.isEmpty()) return replay(winner.get(0), requestHash);
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        Number orderIdNum = key.getKey();
        if (orderIdNum == null) throw new BusinessException(ErrorCode.INTERNAL);
        long orderId = orderIdNum.longValue();

        // 逐条处理订单行 + 库存扣减/锁定。
        List<Map<String, Object>> items = new ArrayList<>();
        Set<Long> changedProducts = new LinkedHashSet<>();
        for (var line : cart.lines()) {
            long productId = line.productId();
            String type = line.type();
            Long skuId = line.skuId();
            int qty = line.quantity();
            String title = line.title();
            String image = line.image();
            String itemCode = line.itemCode();
            BigDecimal unitPrice = line.price();
            if ("BOOK".equals(type)) {
                int updated = db.update("""
                    UPDATE book_sku SET stock_qty=stock_qty-?, locked_qty=locked_qty+?
                    WHERE sku_id=? AND stock_qty>=? AND sale_price=?
                    """, qty, qty, skuId, qty, unitPrice);
                if (updated != 1) throw new BusinessException(ErrorCode.CONFLICT);
            } else {
                // order_item 有指向单件服装的外键。先锁实物，避免并发插入后双方再升级共享锁。
                var available = db.queryForList("""
                    SELECT id FROM clothing_item WHERE product_id=? AND item_code=? AND status='IN_STOCK' FOR UPDATE
                    """, Long.class, productId, itemCode);
                if (available.isEmpty()) throw new BusinessException(ErrorCode.CONFLICT);
            }

            // 快照读后商品仍可能下架或被调价。锁住当前商品版本直到订单提交，
            // 图书实际售价已由 SKU 条件更新校验，服装则需核对商品表价格。
            var products = db.queryForList("""
                SELECT sale_price FROM product WHERE id=? AND deleted=FALSE AND status='ON_SALE' FOR SHARE
                """, BigDecimal.class, productId);
            if (products.isEmpty() || ("CLOTHING".equals(type) && unitPrice.compareTo(products.get(0)) != 0)) {
                throw new BusinessException(ErrorCode.CONFLICT, "商品状态或价格已变动，请重新确认");
            }

            // 插入订单行。
            KeyHolder itemKey = new GeneratedKeyHolder();
            db.update(con -> {
                var ps = con.prepareStatement("""
                    INSERT INTO order_item(order_id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """, java.sql.Statement.RETURN_GENERATED_KEYS);
                ps.setLong(1, orderId);
                ps.setLong(2, productId);
                ps.setString(3, type);
                if (skuId == null) ps.setNull(4, java.sql.Types.BIGINT); else ps.setLong(4, skuId);
                ps.setString(5, itemCode);
                ps.setString(6, title);
                ps.setString(7, image);
                ps.setBigDecimal(8, unitPrice);
                ps.setInt(9, qty);
                return ps;
            }, itemKey);
            Number orderItemIdNum = itemKey.getKey();
            if (orderItemIdNum == null) throw new BusinessException(ErrorCode.INTERNAL);
            long orderItemId = orderItemIdNum.longValue();

            if ("BOOK".equals(type)) {
                // 写预留与事件。
                db.update("INSERT INTO inventory_reservation(order_item_id,quantity,status) VALUES(?,?,'RESERVED')",
                    orderItemId, qty);
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,?,'ORDER',?,'RESERVE',-?,?)
                    """, productId, skuId, orderItemId, qty, qty);
                BizLogger.stockChange(productId, skuId, null, "RESERVE", qty, orderItemId, "ORDER");
            } else {
                // 服装锁定归属订单行。
                int locked = db.update("UPDATE clothing_item SET status='LOCKED', locked_order_item_id=? WHERE product_id=? AND status='IN_STOCK'",
                    orderItemId, productId);
                if (locked != 1) throw new BusinessException(ErrorCode.CONFLICT);
                // 服装同样写预留，供支付消耗/取消释放统一处理。
                db.update("INSERT INTO inventory_reservation(order_item_id,quantity,status) VALUES(?,1,'RESERVED')",
                    orderItemId);
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,NULL,'ORDER',?,'RESERVE',-1,1)
                    """, productId, orderItemId);
                BizLogger.stockChange(productId, null, itemCode, "RESERVE", 1, orderItemId, "ORDER");
            }
            changedProducts.add(productId);

            // 删除购物车条目。
            if (db.update("DELETE FROM cart_item WHERE id=? AND member_id=? AND selected=TRUE AND quantity=?",
                    line.id(), user.id(), qty) != 1) throw new BusinessException(ErrorCode.CONFLICT);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", String.valueOf(orderItemId));
            item.put("productId", String.valueOf(productId));
            item.put("type", type);
            item.put("skuId", skuId == null ? null : String.valueOf(skuId));
            item.put("itemCode", itemCode);
            item.put("title", title);
            item.put("unitPrice", unitPrice.toPlainString());
            item.put("quantity", qty);
            items.add(item);
        }

        // 事务提交后失效商品详情/列表/首页缓存（库存预留改变了可售数量与售罄标记）。
        for (Long pid : changedProducts) events.publishEvent(new ProductChangedEvent(pid));
        metrics.orderCreated();
        BizLogger.orderStatus(orderId, orderNo, "NONE", "CREATED", "下单成功");
        log.info("订单创建成功 orderId={} orderNo={} memberId={} totalAmount={} items={}",
                orderId, orderNo, user.id(), goodsAmount.add(freight), items.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", String.valueOf(orderId));
        out.put("orderNo", orderNo);
        out.put("status", "CREATED");
        out.put("goodsAmount", goodsAmount.toPlainString());
        out.put("freight", freight.toPlainString());
        out.put("totalAmount", goodsAmount.add(freight).toPlainString());
        out.put("expiresAt", expiresAt.toString());
        out.put("items", items);
        return out;
    }

    private Map<String, Object> existingOrder(Map<String, Object> e, String note) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", String.valueOf(e.get("id")));
        out.put("orderNo", e.get("order_no"));
        out.put("status", e.get("status"));
        out.put("totalAmount", String.valueOf(e.get("total_amount")));
        out.put("note", note);
        return out;
    }

    private Map<String, Object> replay(Map<String, Object> existing, String requestHash) {
        if (!requestHash.equals(existing.get("request_hash")))
            throw new BusinessException(ErrorCode.CONFLICT, "相同请求编号已用于其他商品或金额");
        return existingOrder(existing, "已存在相同请求的订单");
    }

    // ---------- 订单列表 / 详情 ----------

    /**
     * 会员订单列表：兼容 page 深分页，同时支持游标分页（cursor=上一页最后一条订单 id）：
     * WHERE member_id=? AND status=? AND id<? ORDER BY id DESC LIMIT ?，命中 (member_id,status,id) 索引，
     * 深翻页耗时不随页码增长；响应仍为列表，客户端取最后一条 id 作为下一页 cursor。
     */
    List<Map<String, Object>> list(Identity user, String status, Long cursor, int page, int size) {
        StringBuilder sql = new StringBuilder(
            "SELECT id,order_no,status,total_amount,created_at,expires_at FROM order_master WHERE member_id=?");
        List<Object> args = new ArrayList<>();
        args.add(user.id());
        if (status != null && !status.isBlank()) { sql.append(" AND status=?"); args.add(status); }
        if (cursor != null) {
            sql.append(" AND id<?");
            args.add(cursor);
            sql.append(" ORDER BY id DESC LIMIT ?");
            args.add(size);
        } else {
            sql.append(" ORDER BY id DESC LIMIT ? OFFSET ?");
            args.add(size); args.add((page - 1) * size);
        }
        List<Map<String, Object>> rows = db.queryForList(sql.toString(), args.toArray());
        // 批量补充每单商品摘要（首图/标题/数量），供客户端订单卡片展示，避免 N+1 查询。
        Map<Long, List<Map<String, Object>>> itemsByOrder = loadItemSummaries(rows);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : rows) {
            long orderId = ((Number) r.get("id")).longValue();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", String.valueOf(orderId));
            o.put("orderNo", r.get("order_no"));
            o.put("status", r.get("status"));
            o.put("totalAmount", String.valueOf(r.get("total_amount")));
            o.put("createdAt", r.get("created_at"));
            o.put("expiresAt", r.get("expires_at"));
            List<Map<String, Object>> items = itemsByOrder.getOrDefault(orderId, List.of());
            o.put("items", items);
            o.put("itemCount", items.stream().mapToInt(it -> ((Number) it.get("quantity")).intValue()).sum());
            out.add(o);
        }
        return out;
    }

    /** 订单列表商品摘要：按订单 id 批量查询 order_item，保持单次查询。 */
    private Map<Long, List<Map<String, Object>>> loadItemSummaries(List<Map<String, Object>> rows) {
        Map<Long, List<Map<String, Object>>> map = new HashMap<>();
        if (rows.isEmpty()) return map;
        StringBuilder in = new StringBuilder();
        List<Object> idArgs = new ArrayList<>();
        for (var r : rows) {
            if (in.length() > 0) in.append(',');
            in.append('?');
            idArgs.add(((Number) r.get("id")).longValue());
        }
        List<Map<String, Object>> items = db.queryForList(
                "SELECT order_id,product_id,product_type,title,image,quantity FROM order_item WHERE order_id IN ("
                        + in + ") ORDER BY id", idArgs.toArray());
        for (var it : items) {
            long orderId = ((Number) it.get("order_id")).longValue();
            Map<String, Object> io = new LinkedHashMap<>();
            io.put("productId", String.valueOf(it.get("product_id")));
            io.put("type", it.get("product_type"));
            io.put("title", it.get("title"));
            io.put("image", it.get("image"));
            io.put("quantity", it.get("quantity"));
            map.computeIfAbsent(orderId, k -> new ArrayList<>()).add(io);
        }
        return map;
    }

    Map<String, Object> detail(Identity user, long orderId) {
        var rows = db.queryForList(
            "SELECT * FROM order_master WHERE id=? AND member_id=?", orderId, user.id());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Map<String, Object> m = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(m.get("id")));
        out.put("orderNo", m.get("order_no"));
        out.put("status", m.get("status"));
        out.put("goodsAmount", String.valueOf(m.get("goods_amount")));
        out.put("freight", String.valueOf(m.get("freight")));
        out.put("totalAmount", String.valueOf(m.get("total_amount")));
        out.put("createdAt", m.get("created_at"));
        out.put("expiresAt", m.get("expires_at"));
        try {
            out.put("address", Json.mapper.readValue(String.valueOf(m.get("address_snapshot")), Map.class));
        } catch (Exception ignored) { out.put("address", null); }
        List<Map<String, Object>> items = db.queryForList(
            "SELECT id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity FROM order_item WHERE order_id=?",
            orderId);
        List<Map<String, Object>> itemList = new ArrayList<>();
        for (var it : items) {
            Map<String, Object> io = new LinkedHashMap<>();
            io.put("id", String.valueOf(it.get("id")));
            io.put("productId", String.valueOf(it.get("product_id")));
            io.put("type", it.get("product_type"));
            io.put("skuId", it.get("sku_id") == null ? null : String.valueOf(it.get("sku_id")));
            io.put("itemCode", it.get("item_code"));
            io.put("title", it.get("title"));
            io.put("image", it.get("image"));
            io.put("unitPrice", String.valueOf(it.get("unit_price")));
            io.put("quantity", it.get("quantity"));
            itemList.add(io);
        }
        out.put("items", itemList);
        out.put("trackingNo", m.get("tracking_no"));
        out.put("shippedAt", m.get("shipped_at"));
        var pay = db.queryForList(
            "SELECT channel FROM pay_record WHERE order_id=? AND status='SUCCESS' ORDER BY id DESC LIMIT 1", orderId);
        out.put("payChannel", pay.isEmpty() ? null : pay.get(0).get("channel"));
        var refund = db.queryForList("""
            SELECT refund_no,amount,status,reason,initiator,remark,created_at,updated_at
            FROM refund_record WHERE order_id=?
            """, orderId);
        if (refund.isEmpty()) {
            out.put("refund", null);
        } else {
            var rr = refund.get(0);
            Map<String, Object> rm = new LinkedHashMap<>();
            rm.put("refundNo", rr.get("refund_no"));
            rm.put("amount", String.valueOf(rr.get("amount")));
            rm.put("status", rr.get("status"));
            rm.put("reason", rr.get("reason"));
            rm.put("initiator", rr.get("initiator"));
            rm.put("remark", rr.get("remark"));
            rm.put("createdAt", rr.get("created_at"));
            rm.put("updatedAt", rr.get("updated_at"));
            out.put("refund", rm);
        }
        return out;
    }

    // ---------- 取消（超时与主动共用） ----------

    @Transactional
    boolean cancel(Identity user, long orderId) {
        var rows = db.queryForList(
            "SELECT order_no,status FROM order_master WHERE id=? AND member_id=? FOR UPDATE", orderId, user.id());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        if (!"CREATED".equals(rows.get(0).get("status"))) throw new BusinessException(ErrorCode.CONFLICT);
        return cancelLocked(orderId, (String) rows.get(0).get("order_no"), "会员取消");
    }

    @Transactional
    boolean expireOne(long orderId, LocalDateTime before) {
        var rows = db.queryForList("""
            SELECT order_no FROM order_master WHERE id=? AND status='CREATED' AND expires_at<=? FOR UPDATE
            """, orderId, before);
        return !rows.isEmpty() && cancelLocked(orderId, (String) rows.get(0).get("order_no"), "超时未支付自动关单");
    }

    private boolean cancelLocked(long orderId, String orderNo, String reason) {
        if (!payments.closeForCancellation(orderId)) return false;
        if (db.update("UPDATE order_master SET status='CANCELLED' WHERE id=? AND status='CREATED'", orderId) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        releaseStock(orderId);
        BizLogger.orderStatus(orderId, orderNo, "CREATED", "CANCELLED", reason);
        return true;
    }

    /** 只释放未付款订单的预留库存。 */
    private void releaseStock(long orderId) {
        List<Map<String, Object>> items = db.queryForList(
            "SELECT id,product_id,product_type,sku_id,quantity FROM order_item WHERE order_id=?", orderId);
        for (var it : items) {
            long orderItemId = ((Number) it.get("id")).longValue();
            long productId = ((Number) it.get("product_id")).longValue();
            String type = String.valueOf(it.get("product_type"));
            int qty = ((Number) it.get("quantity")).intValue();

            // 只释放 RESERVED 的预留。
            int rel = db.update(
                "UPDATE inventory_reservation SET status='RELEASED' WHERE order_item_id=? AND status='RESERVED'",
                orderItemId);
            if (rel != 1) throw new BusinessException(ErrorCode.CONFLICT, "订单库存预留异常");

            if ("BOOK".equals(type)) {
                Long skuId = ((Number) it.get("sku_id")).longValue();
                if (db.update("UPDATE book_sku SET stock_qty=stock_qty+?, locked_qty=locked_qty-? WHERE sku_id=? AND locked_qty>=?",
                    qty, qty, skuId, qty) != 1) throw new BusinessException(ErrorCode.CONFLICT, "图书预留数量异常");
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,?,'ORDER',?,'RELEASE',?,-?)
                    """, productId, skuId, orderItemId, qty, qty);
                BizLogger.stockChange(productId, skuId, null, "RELEASE", qty, orderItemId, "ORDER");
            } else {
                if (db.update("UPDATE clothing_item SET status='IN_STOCK', locked_order_item_id=NULL WHERE product_id=? AND locked_order_item_id=?",
                    productId, orderItemId) != 1) throw new BusinessException(ErrorCode.CONFLICT, "服装预留状态异常");
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,NULL,'ORDER',?,'RELEASE',1,-1)
                    """, productId, orderItemId);
                BizLogger.stockChange(productId, null, null, "RELEASE", 1, orderItemId, "ORDER");
            }
            events.publishEvent(new ProductChangedEvent(productId));
        }
    }

    // ---------- 确认收货 ----------

    /** 退货入库：已支付（CONSUMED）库存退回可售，用于退款（未发货）。 */
    void returnStock(long orderId) {
        List<Map<String, Object>> items = db.queryForList(
            "SELECT id,product_id,product_type,sku_id,item_code,quantity FROM order_item WHERE order_id=?", orderId);
        for (var it : items) {
            long orderItemId = ((Number) it.get("id")).longValue();
            long productId = ((Number) it.get("product_id")).longValue();
            String type = String.valueOf(it.get("product_type"));
            int qty = ((Number) it.get("quantity")).intValue();

            // 只退回 CONSUMED 的（已售）库存，防止重复退回。
            int c = db.update(
                "UPDATE inventory_reservation SET status='RELEASED' WHERE order_item_id=? AND status='CONSUMED'",
                orderItemId);
            if (c != 1) continue;

            if ("BOOK".equals(type)) {
                Long skuId = ((Number) it.get("sku_id")).longValue();
                db.update("UPDATE book_sku SET stock_qty=stock_qty+? WHERE sku_id=?", qty, skuId);
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,?,'ORDER',?,'RETURN',?,0)
                    """, productId, skuId, orderItemId, qty);
                BizLogger.stockChange(productId, skuId, null, "RETURN", qty, orderItemId, "REFUND");
            } else {
                // 按订单行记录的 item_code 精确恢复本单卖出的那一件，避免同商品多件 SOLD 时全部误恢复。
                String itemCode = String.valueOf(it.get("item_code"));
                db.update("UPDATE clothing_item SET status='IN_STOCK' WHERE item_code=? AND product_id=? AND status='SOLD'",
                    itemCode, productId);
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,NULL,'ORDER',?,'RETURN',1,0)
                    """, productId, orderItemId);
                BizLogger.stockChange(productId, null, itemCode, "RETURN", 1, orderItemId, "REFUND");
            }
            events.publishEvent(new StockReturnedEvent(productId, orderItemId));
            events.publishEvent(new ProductChangedEvent(productId));
        }
    }

    @Transactional
    void confirm(Identity user, long orderId) {
        int n = db.update(
            "UPDATE order_master SET status='COMPLETED' WHERE id=? AND member_id=? AND status='SHIPPED'",
            orderId, user.id());
        if (n != 1) throw new BusinessException(ErrorCode.CONFLICT);
        String orderNo = db.queryForObject("SELECT order_no FROM order_master WHERE id=?", String.class, orderId);
        BizLogger.orderStatus(orderId, orderNo, "SHIPPED", "COMPLETED", "会员确认收货");
    }

    // ---------- 订单号 ----------

    private String orderNo() {
        return "O" + UUID.randomUUID().toString().replace("-", "");
    }

}
