package cn.shiguang.trade;

import cn.shiguang.common.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** 管理端订单履约：列表/搜索、详情、发货（必填物流单号）、退款（同意）与驳回会员退款申请。 */
@RestController
@RequestMapping("/api/admin/order")
class AdminTradeController {
    private final JdbcTemplate db;
    private final RefundService refundService;
    private final TradeNotify tradeNotify;

    AdminTradeController(JdbcTemplate db, RefundService refundService, TradeNotify tradeNotify) {
        this.db = db;
        this.refundService = refundService;
        this.tradeNotify = tradeNotify;
    }

    /**
     * 订单列表：延迟关联深分页——内层只在主键/覆盖索引 (status,id) 上排序分页取 id，外层再回表取 20 行；
     * 同时支持游标分页 cursor=上一页最后一条 id（传 cursor 时忽略 page）、关键词（订单号/会员昵称/手机号）。
     */
    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping
    Result<?> list(@RequestParam(required = false) String status,
                   @RequestParam(required = false) Long cursor,
                   @RequestParam(required = false) String keyword,
                   @RequestParam(required = false) String refundStatus,
                   @RequestParam(defaultValue = "1") int page,
                   @RequestParam(defaultValue = "20") int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        String kw = keyword == null ? null : keyword.trim();
        boolean hasKw = kw != null && !kw.isEmpty();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND o.status=?"); args.add(status); }
        if (refundStatus != null && !refundStatus.isBlank()) {
            where.append(" AND EXISTS(SELECT 1 FROM refund_record r2 WHERE r2.order_id=o.id AND r2.status=?)");
            args.add(refundStatus.trim());
        }
        if (hasKw) {
            where.append(" AND (o.order_no LIKE ? OR m.nickname LIKE ? OR m.phone LIKE ?)");
            String like = "%" + kw + "%";
            args.add(like); args.add(like); args.add(like);
        }
        if (cursor != null) { where.append(" AND o.id<?"); args.add(cursor); }
        String from = hasKw ? "order_master o LEFT JOIN member m ON m.id=o.member_id" : "order_master o";
        String inner = "SELECT o.id FROM " + from + where
                + (cursor != null ? " ORDER BY o.id DESC LIMIT ?" : " ORDER BY o.id DESC LIMIT ? OFFSET ?");
        args.add(size);
        if (cursor == null) args.add((page - 1) * size);
        List<Map<String, Object>> rows = db.queryForList("""
            SELECT o.id,o.order_no,o.member_id,o.status,o.goods_amount,o.total_amount,o.created_at,o.shipped_at,
                   o.tracking_no,m.nickname AS member_nickname,m.phone AS member_phone,
                   rr.status AS refund_status,rr.refund_no AS refund_no,rr.initiator AS refund_initiator
            FROM (%s) k JOIN order_master o ON o.id=k.id
            LEFT JOIN member m ON m.id=o.member_id
            LEFT JOIN refund_record rr ON rr.order_id=o.id
            ORDER BY o.id DESC
            """.formatted(inner), args.toArray());
        Map<Long, List<Map<String, Object>>> itemsByOrder = loadItems(rows);
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : rows) {
            long orderId = ((Number) r.get("id")).longValue();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", String.valueOf(orderId));
            o.put("orderNo", r.get("order_no"));
            o.put("memberId", String.valueOf(r.get("member_id")));
            o.put("memberNickname", r.get("member_nickname"));
            o.put("memberPhone", r.get("member_phone"));
            o.put("status", r.get("status"));
            o.put("goodsAmount", String.valueOf(r.get("goods_amount")));
            o.put("totalAmount", String.valueOf(r.get("total_amount")));
            List<Map<String, Object>> items = itemsByOrder.getOrDefault(orderId, List.of());
            o.put("items", items);
            o.put("itemCount", items.stream().mapToInt(it -> ((Number) it.get("quantity")).intValue()).sum());
            o.put("trackingNo", r.get("tracking_no"));
            o.put("shippedAt", r.get("shipped_at"));
            o.put("refundStatus", r.get("refund_status"));
            o.put("refundNo", r.get("refund_no"));
            o.put("refundInitiator", r.get("refund_initiator"));
            o.put("createdAt", r.get("created_at"));
            out.add(o);
        }
        return Result.ok(out);
    }

    /** 管理端订单详情：订单、会员、收货地址快照、商品明细、支付记录、退款申请/处理记录。 */
    @NeedLogin({"ADMIN", "OPERATOR"})
    @GetMapping("/{id}")
    Result<?> detail(@PathVariable long id) {
        var rows = db.queryForList("""
            SELECT o.*,m.nickname AS member_nickname,m.phone AS member_phone
            FROM order_master o LEFT JOIN member m ON m.id=o.member_id
            WHERE o.id=?
            """, id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Map<String, Object> m = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(m.get("id")));
        out.put("orderNo", m.get("order_no"));
        out.put("status", m.get("status"));
        out.put("memberId", String.valueOf(m.get("member_id")));
        out.put("memberNickname", m.get("member_nickname"));
        out.put("memberPhone", m.get("member_phone"));
        out.put("goodsAmount", String.valueOf(m.get("goods_amount")));
        out.put("freight", String.valueOf(m.get("freight")));
        out.put("totalAmount", String.valueOf(m.get("total_amount")));
        out.put("createdAt", m.get("created_at"));
        out.put("expiresAt", m.get("expires_at"));
        out.put("shippedAt", m.get("shipped_at"));
        out.put("trackingNo", m.get("tracking_no"));
        out.put("shippedBy", m.get("shipped_by"));
        try {
            out.put("address", m.get("address_snapshot") == null ? null
                    : Json.mapper.readValue(String.valueOf(m.get("address_snapshot")), Map.class));
        } catch (Exception e) {
            out.put("address", null);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (var it : db.queryForList(
                "SELECT id,product_id,product_type,sku_id,item_code,title,image,unit_price,quantity,grade FROM order_item WHERE order_id=? ORDER BY id",
                id)) {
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
            io.put("grade", it.get("grade"));
            items.add(io);
        }
        out.put("items", items);
        var pay = db.queryForList(
            "SELECT pay_no,channel,amount,status,transaction_no,created_at FROM pay_record WHERE order_id=? ORDER BY id DESC LIMIT 1",
            id);
        if (pay.isEmpty()) {
            out.put("pay", null);
        } else {
            var p = pay.get(0);
            Map<String, Object> po = new LinkedHashMap<>();
            po.put("payNo", p.get("pay_no"));
            po.put("channel", p.get("channel"));
            po.put("amount", String.valueOf(p.get("amount")));
            po.put("status", p.get("status"));
            po.put("transactionNo", p.get("transaction_no"));
            po.put("createdAt", p.get("created_at"));
            out.put("pay", po);
        }
        var refund = db.queryForList("""
            SELECT refund_no,amount,status,reason,initiator,remark,operator_id,created_at,updated_at
            FROM refund_record WHERE order_id=?
            """, id);
        if (refund.isEmpty()) {
            out.put("refund", null);
        } else {
            var r = refund.get(0);
            Map<String, Object> ro = new LinkedHashMap<>();
            ro.put("refundNo", r.get("refund_no"));
            ro.put("amount", String.valueOf(r.get("amount")));
            ro.put("status", r.get("status"));
            ro.put("reason", r.get("reason"));
            ro.put("initiator", r.get("initiator"));
            ro.put("remark", r.get("remark"));
            ro.put("operatorId", r.get("operator_id"));
            ro.put("createdAt", r.get("created_at"));
            ro.put("updatedAt", r.get("updated_at"));
            out.put("refund", ro);
        }
        return Result.ok(out);
    }

    /** 订单列表商品摘要：按订单 id 批量查询 order_item，保持单次查询。 */
    private Map<Long, List<Map<String, Object>>> loadItems(List<Map<String, Object>> rows) {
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
                "SELECT order_id,product_id,product_type,title,image,unit_price,quantity FROM order_item WHERE order_id IN ("
                        + in + ") ORDER BY id", idArgs.toArray());
        for (var it : items) {
            long orderId = ((Number) it.get("order_id")).longValue();
            Map<String, Object> io = new LinkedHashMap<>();
            io.put("productId", String.valueOf(it.get("product_id")));
            io.put("type", it.get("product_type"));
            io.put("title", it.get("title"));
            io.put("image", it.get("image"));
            io.put("unitPrice", String.valueOf(it.get("unit_price")));
            io.put("quantity", it.get("quantity"));
            map.computeIfAbsent(orderId, k -> new ArrayList<>()).add(io);
        }
        return map;
    }

    /** 发货：仅 PAID 订单可发，必填物流单号，存在待审核/处理中的退款申请时不可发货；记录操作人与物流单号。 */
    @NeedLogin({"ADMIN", "OPERATOR"})
    @Transactional
    @PostMapping("/{id}/ship")
    Result<?> ship(@CurrentUser Identity user, @PathVariable long id, @RequestBody(required = false) ShipReq req) {
        String tracking = req == null || req.trackingNo() == null ? "" : req.trackingNo().trim();
        if (tracking.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "请填写物流单号后再发货");
        if (tracking.length() > 80) throw new BusinessException(ErrorCode.INVALID, "物流单号不能超过 80 个字符");
        int n = db.update("""
            UPDATE order_master SET status='SHIPPED', shipped_by=?, tracking_no=?, shipped_at=NOW()
            WHERE id=? AND status='PAID'
              AND NOT EXISTS(SELECT 1 FROM refund_record WHERE order_id=? AND status NOT IN ('SUCCESS','FAILED','REJECTED'))
            """, user.id(), tracking, id, id);
        if (n != 1) {
            var rows = db.queryForList("SELECT status FROM order_master WHERE id=?", id);
            if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
            String status = String.valueOf(rows.get(0).get("status"));
            if (!"PAID".equals(status)) {
                throw new BusinessException(ErrorCode.CONFLICT, "只有已支付待发货的订单可以发货（当前状态：" + status + "）");
            }
            throw new BusinessException(ErrorCode.CONFLICT, "订单存在退款申请或处理中的退款，不能发货");
        }
        String orderNo = db.queryForObject("SELECT order_no FROM order_master WHERE id=?", String.class, id);
        BizLogger.orderStatus(id, orderNo, "PAID", "SHIPPED", "运营发货 trackingNo=" + tracking);
        tradeNotify.orderShipped(id);
        return Result.ok(null);
    }

    record ShipReq(String trackingNo) {}

    /** 整单退款 / 同意会员退款申请：未发货退款成功才释放实物；余额支付原路退回余额。 */
    @NeedLogin("ADMIN")
    @PostMapping("/{id}/refund")
    Result<?> refund(@CurrentUser Identity user, @PathVariable long id) {
        return Result.ok(refundService.refund(id, user.id()));
    }

    /** 驳回会员退款申请：保留订单状态并记录驳回原因。 */
    @NeedLogin("ADMIN")
    @PostMapping("/{id}/refund-reject")
    Result<?> refundReject(@CurrentUser Identity user, @PathVariable long id, @RequestBody(required = false) RejectReq req) {
        return Result.ok(refundService.rejectApplied(id, user.id(), req == null ? null : req.remark()));
    }

    record RejectReq(String remark) {}
}
