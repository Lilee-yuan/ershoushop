package cn.shiguang.trade;

import cn.shiguang.common.BizLogger;
import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import cn.shiguang.common.ProductChangedEvent;
import cn.shiguang.common.StockConsumedEvent;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 支付：发起支付（生成唯一商户支付单）、模拟回调、查询状态。
 * 支付成功：订单 CREATED→PAID，库存 RESERVED→CONSUMED（图书 locked_qty 减、服装转 SOLD）。
 * 回调幂等：重复通知不重复变更状态。
 */
@Service
class PayService {
    private static final Logger log = LoggerFactory.getLogger(PayService.class);
    private final JdbcTemplate db;
    private final WxPayService wxPay;
    private final ApplicationEventPublisher events;
    private final BizMetrics metrics;

    PayService(JdbcTemplate db, WxPayService wxPay, ApplicationEventPublisher events, BizMetrics metrics) {
        this.db = db;
        this.wxPay = wxPay;
        this.events = events;
        this.metrics = metrics;
    }

    // ---------- 发起支付 ----------

    @Transactional
    Map<String, Object> pay(Identity user, long orderId) {
        var order = lockPayable(user, orderId);
        String orderNo = String.valueOf(order.get("order_no"));
        BigDecimal amount = (BigDecimal) order.get("total_amount");
        var existing = db.queryForList(
            "SELECT pay_no,status,prepay_id,channel FROM pay_record WHERE order_id=? FOR UPDATE", orderId);
        var rec = existing.isEmpty() ? null : existing.get(0);
        String payNo;
        String prepayId = null;
        if (rec == null || "CLOSED".equals(rec.get("status"))) {
            // order_id 唯一。失败后复用原行但换商户单号，旧通知不能命中新支付。
            payNo = "P" + UUID.randomUUID().toString().replace("-", "").substring(0, 30);
            LocalDateTime check = wxPay.isMock() ? null : LocalDateTime.now().plusSeconds(30);
            if (rec == null) {
                db.update("""
                    INSERT INTO pay_record(order_id,pay_no,channel,amount,status,next_check)
                    VALUES(?,?,'WECHAT',?,'PAYING',?)
                    """, orderId, payNo, amount, check);
            } else {
                int updated = db.update("""
                    UPDATE pay_record SET pay_no=?,status='PAYING',prepay_id=NULL,transaction_no=NULL,next_check=?
                    WHERE order_id=? AND status='CLOSED' AND channel='WECHAT'
                    """, payNo, check, orderId);
                if (updated != 1) throw new BusinessException(ErrorCode.CONFLICT);
            }
        } else {
            if (!"WECHAT".equals(rec.get("channel")) || !Set.of("CREATED","PAYING").contains(rec.get("status"))) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
            payNo = (String) rec.get("pay_no");
            prepayId = (String) rec.get("prepay_id");
            if ("CREATED".equals(rec.get("status"))) {
                db.update("UPDATE pay_record SET status='PAYING',next_check=? WHERE pay_no=?",
                        wxPay.isMock() ? null : LocalDateTime.now().plusSeconds(30), payNo);
            }
        }
        Map<String, Object> params;
        if (prepayId == null || prepayId.isBlank()) {
            var pre = wxPay.prepay(payNo, amount, openidOf(user.id()), "拾光集订单 " + orderNo);
            db.update("UPDATE pay_record SET prepay_id=? WHERE pay_no=?", pre.prepayId(), payNo);
            params = pre.params();
        } else {
            params = wxPay.repayParams(prepayId);
        }
        return Map.of("payNo", payNo, "orderId", String.valueOf(orderId), "orderNo", orderNo,
                "amount", amount.toPlainString(), "mock", wxPay.isMock(), "status", "PAYING", "prepay", params);
    }

    private Map<String, Object> lockPayable(Identity user, long orderId) {
        var rows = db.queryForList("""
            SELECT order_no,total_amount,status,CASE WHEN expires_at <= CURRENT_TIMESTAMP THEN 1 ELSE 0 END AS expired
            FROM order_master WHERE id=? AND member_id=? FOR UPDATE
            """, orderId, user.id());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var order = rows.get(0);
        if (!"CREATED".equals(order.get("status"))) {
            throw new BusinessException(ErrorCode.CONFLICT, "订单状态已变化，请刷新订单");
        }
        if (((Number) order.get("expired")).intValue() != 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "订单已超时，无法继续支付");
        }
        return order;
    }

    // ---------- 余额支付（整单，全额抵扣；余额不足不可用） ----------

    /**
     * 会员使用账户余额支付整单：锁订单与余额，余额充足则扣减并写 balance_log（ORDER_PAY 负数金额），
     * 复用/覆盖该订单唯一支付单为 BALANCE/SUCCESS，订单 CREATED→PAID 并消耗预留库存。
     * 若此前已发起微信支付（PAYING）且为真实渠道，先调用关单确认未支付后再切换，避免重复扣款。
     */
    @Transactional
    Map<String, Object> payWithBalance(Identity user, long orderId) {
        var order = lockPayable(user, orderId);
        String orderNo = String.valueOf(order.get("order_no"));
        BigDecimal amount = new BigDecimal(String.valueOf(order.get("total_amount")));
        if (amount.signum() <= 0) throw new BusinessException(ErrorCode.CONFLICT, "订单金额异常，无法使用余额支付");

        var bal = db.queryForList("SELECT balance FROM member_balance WHERE member_id=? FOR UPDATE", user.id());
        BigDecimal available = bal.isEmpty() ? BigDecimal.ZERO
                : new BigDecimal(String.valueOf(bal.get(0).get("balance")));
        if (available.compareTo(amount) < 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "余额不足：当前可用余额 ¥"
                    + available.setScale(2, java.math.RoundingMode.HALF_UP) + "，本单需支付 ¥" + amount.toPlainString());
        }

        var existing = db.queryForList(
            "SELECT id,pay_no,status,channel FROM pay_record WHERE order_id=? FOR UPDATE", orderId);
        String payNo;
        if (!existing.isEmpty()) {
            Map<String, Object> rec = existing.get(0);
            String payStatus = String.valueOf(rec.get("status"));
            if ("SUCCESS".equals(payStatus)) {
                throw new BusinessException(ErrorCode.CONFLICT, "订单已支付，请勿重复支付");
            }
            payNo = String.valueOf(rec.get("pay_no"));
            if ("WECHAT".equals(rec.get("channel")) && !"CLOSED".equals(payStatus) && !wxPay.isMock()) {
                try {
                    wxPay.close(payNo);
                } catch (Exception e) {
                    log.warn("余额支付前关闭微信预支付单失败，拒绝切换支付方式：orderId={} payNo={} err={}",
                            orderId, payNo, e.getMessage());
                    throw new BusinessException(ErrorCode.CONFLICT, "该订单存在进行中的微信支付，请稍后刷新订单状态后再试");
                }
            }
            db.update("""
                UPDATE pay_record SET channel='BALANCE',status='SUCCESS',transaction_no=NULL,prepay_id=NULL,next_check=NULL
                WHERE id=?
                """, rec.get("id"));
        } else {
            payNo = "B" + UUID.randomUUID().toString().replace("-", "").substring(0, 30);
            db.update("""
                INSERT INTO pay_record(order_id,pay_no,channel,amount,status)
                VALUES(?,?,'BALANCE',?,'SUCCESS')
                """, orderId, payNo, amount);
        }

        int deducted = db.update(
            "UPDATE member_balance SET balance=balance-?, version=version+1 WHERE member_id=? AND balance>=?",
            amount, user.id(), amount);
        if (deducted != 1) throw new BusinessException(ErrorCode.CONFLICT, "余额不足，请充值或选择微信支付");
        BigDecimal after = new BigDecimal(String.valueOf(
                db.queryForObject("SELECT balance FROM member_balance WHERE member_id=?", Object.class, user.id())));
        db.update("""
            INSERT INTO balance_log(member_id,change_type,amount,balance_after,ref_id,ref_no,remark)
            VALUES(?,?,?,?,?,?,?)
            """, user.id(), "ORDER_PAY", amount.negate(), after, orderId, orderNo, "订单余额支付");

        int ord = db.update("UPDATE order_master SET status='PAID' WHERE id=? AND status='CREATED'", orderId);
        if (ord != 1) throw new BusinessException(ErrorCode.CONFLICT, "订单状态已变化，请刷新订单");
        consumeInventory(orderId);
        metrics.payAttempt(true);
        BizLogger.orderStatus(orderId, orderNo, "CREATED", "PAID", "余额支付成功 payNo=" + payNo);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payNo", payNo);
        out.put("orderId", String.valueOf(orderId));
        out.put("orderNo", orderNo);
        out.put("amount", amount.toPlainString());
        out.put("balanceAfter", after.toPlainString());
        out.put("channel", "BALANCE");
        out.put("paid", true);
        out.put("orderStatus", "PAID");
        return out;
    }

    /** 会员在商户 AppID 下的 openid（微信 JSAPI 下单必填）；查询失败返回 null 由渠道层明确报错。 */
    private String openidOf(long memberId) {
        try {
            return db.queryForObject("SELECT openid FROM member WHERE id=?", String.class, memberId);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- 关单、查单与支付回调 ----------

    /** 调用方须先锁定 CREATED 订单。返回 false 表示渠道已收款，本事务改为补记支付。 */
    boolean closeForCancellation(long orderId) {
        var rows = db.queryForList("SELECT pay_no,channel,status FROM pay_record WHERE order_id=? FOR UPDATE", orderId);
        if (rows.isEmpty()) return true;
        var rec = rows.get(0);
        if ("CLOSED".equals(rec.get("status"))) return true;
        if (!"WECHAT".equals(rec.get("channel")) || "SUCCESS".equals(rec.get("status"))) {
            throw new BusinessException(ErrorCode.CONFLICT, "支付状态异常，暂不能取消");
        }
        String payNo = (String) rec.get("pay_no");
        if (!wxPay.isMock() && !closeAtWeChat(payNo)) return false;
        closeLocal(payNo);
        return true;
    }

    private boolean closeAtWeChat(String payNo) {
        var result = wxPay.queryTradeState(payNo);
        if ("NOTPAY".equals(result.state())) {
            try {
                wxPay.close(payNo);
                return true;
            } catch (BusinessException e) {
                // 查单与关单之间可能刚好付款，或关单响应丢失。未知结果绝不能释放库存。
                result = wxPay.queryTradeState(payNo);
            }
        }
        if (result.success()) {
            notify(result);
            return false;
        }
        if ("CLOSED".equals(result.state())) return true;
        throw new BusinessException(ErrorCode.CONFLICT, "微信支付结果确认中，请稍后重试");
    }

    private void closeLocal(String payNo) {
        int n = db.update("""
            UPDATE pay_record SET status='CLOSED',next_check=NULL
            WHERE pay_no=? AND channel='WECHAT' AND status IN ('CREATED','PAYING','UNKNOWN')
            """, payNo);
        if (n != 1) throw new BusinessException(ErrorCode.CONFLICT);
    }

    /** 查单时不占用数据库连接；仅写回结果时通过代理打开事务。 */
    WxPayService.ChannelResult queryPayment(String payNo) {
        return wxPay.isMock() ? null : wxPay.queryTradeState(payNo);
    }

    @Transactional
    void reconcile(WxPayService.ChannelResult result) {
        if (result.success()) notify(result);
        else if ("CLOSED".equals(result.state())) closeLocal(result.payNo());
    }

    @Transactional
    Map<String, Object> notify(WxPayService.ChannelResult result) {
        String payNo = result.payNo();
        // 锁顺序始终是订单 → 支付单 → 库存/退款。锁定后再检查单号，防止旧通知覆盖新支付。
        var orders = db.queryForList("""
            SELECT id,status,total_amount,order_no FROM order_master
            WHERE id=(SELECT order_id FROM pay_record WHERE pay_no=?) FOR UPDATE
            """, payNo);
        if (orders.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var order = orders.get(0);
        long orderId = ((Number) order.get("id")).longValue();
        String status = (String) order.get("status");
        var records = db.queryForList("""
            SELECT status,amount,transaction_no FROM pay_record
            WHERE order_id=? AND pay_no=? AND channel='WECHAT' FOR UPDATE
            """, orderId, payNo);
        if (records.isEmpty()) throw new BusinessException(ErrorCode.CONFLICT);
        var rec = records.get(0);
        String payStatus = (String) rec.get("status");
        if (!result.success()) {
            if (!wxPay.isMock() || "SUCCESS".equals(payStatus)) throw new BusinessException(ErrorCode.CONFLICT);
            if (!"CLOSED".equals(payStatus)) {
                closeLocal(payNo);
                metrics.payAttempt(false);
            }
            // 由控制器在事务提交后返回失败，避免 CLOSED 被业务异常回滚。
            return confirmOk(orderId, payNo);
        }
        BigDecimal amount = (BigDecimal) rec.get("amount");
        if (amount.compareTo((BigDecimal) order.get("total_amount")) != 0 ||
                !wxPay.isMock() && (result.totalCents() == null || result.totalCents() != amount.movePointRight(2).longValueExact()
                        || result.transactionNo() == null || result.transactionNo().isBlank())) {
            throw new BusinessException(ErrorCode.CONFLICT, "支付金额或交易号校验失败");
        }
        if ("SUCCESS".equals(payStatus)) {
            if (!Objects.equals(rec.get("transaction_no"), result.transactionNo())) {
                throw new BusinessException(ErrorCode.CONFLICT, "支付交易号不一致");
            }
            if ("CANCELLED".equals(status)) queueLateRefund(orderId, amount);
            return confirmOk(orderId, payNo);
        }
        if (!"CANCELLED".equals(status) && (!"CREATED".equals(status) || "CLOSED".equals(payStatus))) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        int n = db.update("""
            UPDATE pay_record SET status='SUCCESS',transaction_no=?,next_check=NULL
            WHERE pay_no=? AND status IN ('PAYING','CREATED','UNKNOWN','CLOSED')
            """, result.transactionNo(), payNo);
        if (n != 1) throw new BusinessException(ErrorCode.CONFLICT);

        if ("CANCELLED".equals(status)) {
            queueLateRefund(orderId, amount);
        } else {
            int ord = db.update("UPDATE order_master SET status='PAID' WHERE id=? AND status='CREATED'", orderId);
            if (ord != 1) throw new BusinessException(ErrorCode.CONFLICT);
            consumeInventory(orderId);
            BizLogger.orderStatus(orderId, (String) order.get("order_no"), "CREATED", "PAID", "支付成功 payNo=" + payNo);
            metrics.payAttempt(true);
        }
        return confirmOk(orderId, payNo);
    }

    /** 和到账记录一起提交，提交后由退款任务发起；已走正常整单退款的订单不再发起。 */
    private void queueLateRefund(long orderId, BigDecimal amount) {
        if (!db.queryForList("SELECT status FROM refund_record WHERE order_id=? FOR UPDATE", orderId).isEmpty()) return;
        db.update("""
            INSERT INTO refund_record(order_id,refund_no,amount,initiator,reason,status,next_check)
            VALUES(?,?,?,'SYSTEM','订单取消后收到支付成功通知','REQUESTED',NULL)
            """, orderId, "L" + UUID.randomUUID().toString().replace("-", "").substring(0, 30), amount);
        metrics.latePayment();
        log.warn("已取消订单收到付款，登记原路退款 orderId={}", orderId);
    }

    /** 消耗库存：RESERVED→CONSUMED，图书 locked_qty 减，服装转 SOLD。 */
    private void consumeInventory(long orderId) {
        List<Map<String, Object>> items = db.queryForList(
            "SELECT id,product_id,product_type,sku_id,item_code,quantity FROM order_item WHERE order_id=?", orderId);
        for (var it : items) {
            long orderItemId = ((Number) it.get("id")).longValue();
            long productId = ((Number) it.get("product_id")).longValue();
            String type = String.valueOf(it.get("product_type"));
            int qty = ((Number) it.get("quantity")).intValue();

            // 只处理 RESERVED 的预留（幂等，防止重复通知二次消耗）。
            int c = db.update(
                "UPDATE inventory_reservation SET status='CONSUMED' WHERE order_item_id=? AND status='RESERVED'",
                orderItemId);
            if (c != 1) throw new BusinessException(ErrorCode.CONFLICT, "订单库存预留异常");

            if ("BOOK".equals(type)) {
                Long skuId = ((Number) it.get("sku_id")).longValue();
                if (db.update("UPDATE book_sku SET locked_qty=locked_qty-? WHERE sku_id=? AND locked_qty>=?", qty, skuId, qty) != 1)
                    throw new BusinessException(ErrorCode.CONFLICT, "图书预留数量异常");
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,?,'ORDER',?,'CONSUME',0,-?)
                    """, productId, skuId, orderItemId, qty);
                BizLogger.stockChange(productId, skuId, null, "CONSUME", qty, orderItemId, "ORDER");
                // 通知成本批次按 FIFO 分摊出库（阶段十定价成本底座），失败不影响支付主流程。
                publishConsumed(productId, skuId, null, qty, orderItemId);
            } else {
                if (db.update("UPDATE clothing_item SET status='SOLD', locked_order_item_id=NULL WHERE product_id=? AND locked_order_item_id=?",
                    productId, orderItemId) != 1) throw new BusinessException(ErrorCode.CONFLICT, "服装预留状态异常");
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,NULL,'ORDER',?,'CONSUME',0,-1)
                    """, productId, orderItemId);
                Object itemCode = db.queryForList("SELECT item_code FROM clothing_item WHERE product_id=?", productId)
                    .stream().findFirst().map(r -> r.get("item_code")).orElse(null);
                BizLogger.stockChange(productId, null, itemCode == null ? null : String.valueOf(itemCode), "CONSUME", 1, orderItemId, "ORDER");
                publishConsumed(productId, null, itemCode == null ? null : String.valueOf(itemCode), 1, orderItemId);
            }
            // 支付消耗后库存/售罄状态变化 -> 事务提交后失效商品详情、列表、首页、热销缓存。
            events.publishEvent(new ProductChangedEvent(productId));
        }
    }

    private void publishConsumed(long productId, Long skuId, String itemCode, int qty, long orderItemId) {
        try {
            events.publishEvent(new StockConsumedEvent(productId, skuId, itemCode, qty, orderItemId));
        } catch (Exception ignored) {
            // 成本分摊属审计增强，异常不影响支付结果；下次快照前由对账补记。
        }
    }

    private Map<String, Object> confirmOk(long orderId, String payNo) {
        String status = db.queryForObject("SELECT status FROM order_master WHERE id=? FOR UPDATE", String.class, orderId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payNo", payNo);
        out.put("orderId", String.valueOf(orderId));
        out.put("orderStatus", status);
        // 订单已取消/关闭时支付单虽成功，但订单并未支付，不能报 paid=true。
        out.put("paid", "PAID".equals(status) || "SHIPPED".equals(status) || "COMPLETED".equals(status));
        return out;
    }

    // ---------- 查询支付状态 ----------

    Map<String, Object> payStatus(Identity user, long orderId) {
        var rows = db.queryForList(
            "SELECT id,status FROM order_master WHERE id=? AND member_id=?", orderId, user.id());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        String status = String.valueOf(rows.get(0).get("status"));
        var pay = db.queryForList(
            "SELECT status FROM pay_record WHERE order_id=? ORDER BY id DESC LIMIT 1", orderId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", String.valueOf(orderId));
        out.put("orderStatus", status);
        out.put("payStatus", pay.isEmpty() ? null : pay.get(0).get("status"));
        out.put("paid", "PAID".equals(status) || "SHIPPED".equals(status) || "COMPLETED".equals(status));
        return out;
    }
}
