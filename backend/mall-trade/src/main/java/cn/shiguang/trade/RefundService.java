package cn.shiguang.trade;

import cn.shiguang.common.BizLogger;
import cn.shiguang.common.BizMetrics;
import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 整单退款：支持管理员发起、会员申请（APPLIED 待审核）→ 管理员同意/驳回。
 *  - 未发货（PAID）退款成功才释放实物一次；已发货/已完成退款不自动入可售（需运营线下确认退货）。
 *  - 支付渠道为余额（BALANCE）时原路退回会员余额；微信渠道 mock 直接成功，真实渠道受理 PROCESSING 由退款回调推进终态。
 *  - 单订单仅一条退款记录（order_id 主键）；失败/驳回后允许重新发起（换新退款单号）。
 */
@Service
class RefundService {
    private static final Logger log = LoggerFactory.getLogger(RefundService.class);
    private final JdbcTemplate db;
    private final OrderService orderService;
    private final WxPayService wxPay;
    private final TradeNotify tradeNotify;

    private final TransactionTemplate transactions;
    private final BizMetrics metrics;

    RefundService(JdbcTemplate db, OrderService orderService, WxPayService wxPay, TradeNotify tradeNotify,
                  PlatformTransactionManager manager, BizMetrics metrics) {
        this.transactions = new TransactionTemplate(manager);
        this.metrics = metrics;
        this.db = db;
        this.orderService = orderService;
        this.wxPay = wxPay;
        this.tradeNotify = tradeNotify;
    }

    /** 退款意图先提交。即使进程在调用前退出，定时任务也能用同一个退款单号继续。 */
    @Transactional(propagation = Propagation.NEVER)
    Map<String, Object> refund(long orderId, long operatorId) {
        var prepared = transactions.execute(tx -> prepare(orderId, operatorId));
        if (!"REQUESTED".equals(prepared.get("status"))) return prepared;
        String refundNo = (String) prepared.get("refundNo");
        try {
            compensateOne(orderId, refundNo);
        } catch (RuntimeException ex) {
            // 不确定时不能换号。租约到期后先查渠道，再决定是否按原号提交。
            log.warn("退款已登记，结果待核对 orderId={} refundNo={}", orderId, refundNo, ex);
        }
        var current = db.queryForMap("SELECT refund_no,status,amount FROM refund_record WHERE order_id=?", orderId);
        return view(orderId, current.get("refund_no"), current.get("status"), current.get("amount"));
    }

    private Map<String, Object> prepare(long orderId, long operatorId) {
        // 锁定订单，校验状态与支付单。
        var rows = db.queryForList(
            "SELECT id,status,total_amount FROM order_master WHERE id=? FOR UPDATE", orderId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        String status = String.valueOf(rows.get(0).get("status"));

        var existing = db.queryForList(
            "SELECT refund_no,status,amount FROM refund_record WHERE order_id=? FOR UPDATE", orderId);
        if (!existing.isEmpty()) {
            Map<String, Object> ex = existing.get(0);
            String exStatus = String.valueOf(ex.get("status"));
            if (Set.of("SUCCESS", "PROCESSING", "REQUESTED").contains(exStatus)) {
                return view(orderId, ex.get("refund_no"), exStatus, ex.get("amount"));
            }
            // APPLIED（用户申请待审核）或 FAILED / REJECTED（重新发起）继续执行退款。
        }
        if (!Set.of("PAID", "SHIPPED", "COMPLETED").contains(status)) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前订单状态不支持退款");
        }

        var pay = db.queryForList(
            "SELECT pay_no,amount,channel FROM pay_record WHERE order_id=? AND status='SUCCESS'", orderId);
        if (pay.isEmpty()) throw new BusinessException(ErrorCode.CONFLICT, "订单没有成功的支付记录，无法退款");
        Map<String, Object> pr = pay.get(0);
        String channel = String.valueOf(pr.get("channel"));
        BigDecimal amount = new BigDecimal(String.valueOf(pr.get("amount")));
        BigDecimal totalAmount = new BigDecimal(String.valueOf(rows.get(0).get("total_amount")));

        if (amount.signum() <= 0 || amount.compareTo(totalAmount) != 0)
            throw new BusinessException(ErrorCode.CONFLICT, "支付与订单金额不一致");

        boolean approved = !existing.isEmpty() && "APPLIED".equals(existing.get(0).get("status"));
        String refundNo = approved ? (String) existing.get(0).get("refund_no") : newRefundNo();
        if (existing.isEmpty()) {
            db.update("""
                INSERT INTO refund_record(order_id,refund_no,amount,initiator,operator_id,status,next_check)
                VALUES(?,?,?,'ADMIN',?,'REQUESTED',NULL)
                """, orderId, refundNo, amount, operatorId);
        } else {
            db.update("""
                UPDATE refund_record SET refund_no=?,amount=?,operator_id=?,status='REQUESTED',remark=NULL,
                  next_check=NULL WHERE order_id=?
                """, refundNo, amount, operatorId, orderId);
        }

        if (wxPay.isMock() || "BALANCE".equals(channel)) {
            markRefundSuccess(orderId, refundNo, status);
            return view(orderId, refundNo, "SUCCESS", amount);
        }
        return view(orderId, refundNo, "REQUESTED", amount);
    }

    /** 会员申请整单退款：订单须已支付（PAID/SHIPPED/COMPLETED），生成 APPLIED 等待管理员审核。 */
    @Transactional
    Map<String, Object> applyByMember(Identity user, long orderId, String reason) {
        String why = reason == null ? null : reason.trim();
        if (why != null && why.isEmpty()) why = null;
        if (why != null && why.length() > 200) why = why.substring(0, 200);
        var rows = db.queryForList(
            "SELECT id,status FROM order_master WHERE id=? AND member_id=? FOR UPDATE", orderId, user.id());
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        String status = String.valueOf(rows.get(0).get("status"));
        if (!Set.of("PAID", "SHIPPED", "COMPLETED").contains(status)) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前订单状态不支持申请退款（仅已支付订单可申请）");
        }
        var existing = db.queryForList(
            "SELECT refund_no,status FROM refund_record WHERE order_id=? FOR UPDATE", orderId);
        if (!existing.isEmpty()) {
            String exStatus = String.valueOf(existing.get(0).get("status"));
            if (Set.of("APPLIED", "REQUESTED", "PROCESSING", "SUCCESS").contains(exStatus)) {
                throw new BusinessException(ErrorCode.CONFLICT, "该订单已有退款申请或退款处理中，请勿重复申请");
            }
        }
        var pay = db.queryForList(
            "SELECT amount FROM pay_record WHERE order_id=? AND status='SUCCESS'", orderId);
        if (pay.isEmpty()) throw new BusinessException(ErrorCode.CONFLICT, "订单尚未支付成功，无需申请退款");
        BigDecimal amount = new BigDecimal(String.valueOf(pay.get(0).get("amount")));
        String refundNo = newRefundNo();
        if (existing.isEmpty()) {
            db.update("""
                INSERT INTO refund_record(order_id,refund_no,amount,reason,initiator,status)
                VALUES(?,?,?,?,'MEMBER','APPLIED')
                """, orderId, refundNo, amount, why);
        } else {
            db.update("""
                UPDATE refund_record SET refund_no=?,amount=?,reason=?,initiator='MEMBER',status='APPLIED',
                  operator_id=NULL,remark=NULL,next_check=NULL
                WHERE order_id=?
                """, refundNo, amount, why, orderId);
        }
        return view(orderId, refundNo, "APPLIED", amount);
    }

    /** 管理员驳回会员退款申请：保留订单状态，记录驳回原因。 */
    @Transactional
    Map<String, Object> rejectApplied(long orderId, long operatorId, String remark) {
        var rows = db.queryForList("SELECT id FROM order_master WHERE id=? FOR UPDATE", orderId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var existing = db.queryForList(
            "SELECT refund_no,status,amount FROM refund_record WHERE order_id=? FOR UPDATE", orderId);
        if (existing.isEmpty() || !"APPLIED".equals(String.valueOf(existing.get(0).get("status")))) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前没有待审核的退款申请");
        }
        String note = remark == null || remark.trim().isEmpty() ? "退款申请未通过审核" : remark.trim();
        if (note.length() > 255) note = note.substring(0, 255);
        db.update("""
            UPDATE refund_record SET status='REJECTED', operator_id=?, remark=?, next_check=NULL
            WHERE order_id=? AND status='APPLIED'
            """, operatorId, note, orderId);
        // 订阅消息：退款被驳回（失败仅告警）。
        tradeNotify.refundResult(orderId, String.valueOf(existing.get(0).get("amount")), "退款申请未通过");
        return view(orderId, existing.get(0).get("refund_no"), "REJECTED", existing.get(0).get("amount"));
    }

    /**
     * 处理微信退款结果通知（已验签解密）：REFUND.SUCCESS 置成功并按未发货规则释放库存；
     * REFUND.CLOSED 置 FAILED；ABNORMAL 保持原单待核对；终态幂等。
     */
    @Transactional
    void handleNotify(WxPayService.ChannelResult r) {
        if (r.refundNo() == null || r.refundNo().isBlank()) throw new BusinessException(ErrorCode.INVALID);
        var orders = db.queryForList("""
            SELECT id,status FROM order_master WHERE id=(SELECT order_id FROM refund_record WHERE refund_no=?) FOR UPDATE
            """, r.refundNo());
        if (orders.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        long id = ((Number) orders.get(0).get("id")).longValue();
        var pay = db.queryForList("""
            SELECT pay_no FROM pay_record WHERE order_id=? AND status='SUCCESS' AND channel='WECHAT' FOR UPDATE
            """, id);
        if (pay.isEmpty() || !Objects.equals(pay.get(0).get("pay_no"), r.payNo())) {
            throw new BusinessException(ErrorCode.CONFLICT, "退款支付单不匹配");
        }
        finishRefund(id, r.refundNo(), (String) orders.get(0).get("status"), r.state());
    }

    private record Dispatch(String payNo, BigDecimal amount, boolean late, boolean requested, boolean first,
                            boolean local) {}

    /** 领取任务、调用渠道、写入结果分开执行。渠道响应可能晚于回调，写回时必须重读订单。 */
    @Transactional(propagation = Propagation.NEVER)
    boolean compensateOne(long orderId, String refundNo) {
        Dispatch request = transactions.execute(tx -> claim(orderId, refundNo));
        if (request == null) return false;
        String state;
        try {
            state = dispatch(request, refundNo);
        } catch (RuntimeException ex) {
            metrics.refundUncertain();
            throw ex;
        }
        return transactions.execute(tx -> {
            String status = db.queryForObject("SELECT status FROM order_master WHERE id=? FOR UPDATE",
                    String.class, orderId);
            return finishRefund(orderId, refundNo, status, state);
        });
    }

    private Dispatch claim(long orderId, String refundNo) {
        var order = db.queryForMap("SELECT status,total_amount FROM order_master WHERE id=? FOR UPDATE", orderId);
        var rows = db.queryForList("""
            SELECT rr.status,rr.initiator,rr.amount,rr.next_check,pr.pay_no,pr.channel,pr.amount AS paid_amount
            FROM refund_record rr JOIN pay_record pr ON pr.order_id=rr.order_id AND pr.status='SUCCESS'
            WHERE rr.order_id=? AND rr.refund_no=? AND rr.status IN ('REQUESTED','PROCESSING')
              AND (rr.next_check IS NULL OR rr.next_check<=?) FOR UPDATE
            """, orderId, refundNo, secondsFromNow(0));
        if (rows.isEmpty()) return null;
        var row = rows.get(0);
        boolean late = "SYSTEM".equals(row.get("initiator"));
        BigDecimal amount = (BigDecimal) row.get("amount");
        boolean balance = "BALANCE".equals(row.get("channel"));
        boolean validOrder = late ? "CANCELLED".equals(order.get("status")) && !balance
                : Set.of("PAID", "SHIPPED", "COMPLETED").contains(order.get("status"));
        if (!validOrder || (!balance && !"WECHAT".equals(row.get("channel"))) || amount.signum() <= 0
                || amount.compareTo((BigDecimal) row.get("paid_amount")) != 0
                || amount.compareTo((BigDecimal) order.get("total_amount")) != 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "退款数据不匹配");
        }
        db.update("UPDATE refund_record SET next_check=? WHERE order_id=? AND refund_no=?",
                secondsFromNow(60), orderId, refundNo);
        return new Dispatch((String) row.get("pay_no"), amount, late, "REQUESTED".equals(row.get("status")),
                row.get("next_check") == null, balance || wxPay.isMock());
    }

    private String dispatch(Dispatch request, String refundNo) {
        if (request.local()) return "SUCCESS";
        if (!request.requested() || !request.first()) {
            String state = wxPay.queryRefund(refundNo);
            if (!request.requested() || !"NOT_FOUND".equals(state)) return state;
        }
        return wxPay.refund(request.payNo(), refundNo, request.amount(), request.amount(),
                request.late() ? "取消订单后到账，原路退回" : "用户申请整单退款");
    }

    private boolean finishRefund(long orderId, String refundNo, String orderStatus, String state) {
        if ("SUCCESS".equals(state)) {
            return markRefundSuccess(orderId, refundNo, orderStatus);
        }
        if ("CLOSED".equals(state)) {
            int updated = db.update("""
                UPDATE refund_record SET status='FAILED',next_check=NULL
                WHERE order_id=? AND refund_no=? AND status IN ('REQUESTED','PROCESSING')
                """, orderId, refundNo);
            if (updated == 1) {
                metrics.refundClosed();
                log.error("退款已关闭，请核查 orderId={} refundNo={}", orderId, refundNo);
            }
        } else if ("PROCESSING".equals(state) || "ABNORMAL".equals(state)) {
            if ("ABNORMAL".equals(state)) {
                metrics.refundUncertain();
                log.error("退款异常，保留原单待人工核对 orderId={} refundNo={}", orderId, refundNo);
            }
            db.update("""
                UPDATE refund_record SET status='PROCESSING',next_check=?
                WHERE order_id=? AND refund_no=? AND status IN ('REQUESTED','PROCESSING')
                """, secondsFromNow(60), orderId, refundNo);
        } else {
            throw new BusinessException(ErrorCode.WECHAT, "退款状态待确认");
        }
        return false;
    }

    /** 退款成功处理：未发货订单释放实物库存（一次性）；余额支付订单原路退回余额。 */
    private boolean markRefundSuccess(long orderId, String refundNo, String orderStatus) {
        int n = db.update(
            "UPDATE refund_record SET status='SUCCESS', next_check=NULL WHERE order_id=? AND refund_no=? AND status IN ('REQUESTED','PROCESSING')",
            orderId, refundNo);
        if (n != 1) return false;

        // 仅未发货（PAID）时退回实物（已售库存 RETURN 入库）。
        if ("PAID".equals(orderStatus)) {
            orderService.returnStock(orderId);
            db.update("UPDATE order_master SET status='CANCELLED' WHERE id=? AND status='PAID'", orderId);
            BizLogger.orderStatus(orderId, null, "PAID", "CANCELLED", "整单退款成功，实物退回可售 refundNo=" + refundNo);
        }
        // 余额支付原路退回余额（微信渠道由渠道退款）。
        var pay = db.queryForList(
            "SELECT channel,amount FROM pay_record WHERE order_id=? AND status='SUCCESS'", orderId);
        if (!pay.isEmpty() && "BALANCE".equals(String.valueOf(pay.get(0).get("channel")))) {
            BigDecimal amount = new BigDecimal(String.valueOf(pay.get(0).get("amount")));
            creditBalanceRefund(orderId, refundNo, amount);
        }
        // 订阅消息：退款成功结果（失败仅告警）。
        tradeNotify.refundResult(orderId, pay.isEmpty() ? "" : String.valueOf(pay.get(0).get("amount")),
                "退款成功，已原路退回");
        return true;
    }

    private void creditBalanceRefund(long orderId, String refundNo, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) return;
        Long memberId = db.queryForObject("SELECT member_id FROM order_master WHERE id=?", Long.class, orderId);
        if (memberId == null) return;
        int updated = db.update(
            "UPDATE member_balance SET balance=balance+?, version=version+1 WHERE member_id=?", amount, memberId);
        if (updated == 0) {
            db.update("INSERT INTO member_balance(member_id,balance,version) VALUES(?,?,1)", memberId, amount);
        }
        BigDecimal after = new BigDecimal(String.valueOf(
                db.queryForObject("SELECT balance FROM member_balance WHERE member_id=?", Object.class, memberId)));
        db.update("""
            INSERT INTO balance_log(member_id,change_type,amount,balance_after,ref_id,ref_no,remark)
            VALUES(?,?,?,?,?,?,?)
            """, memberId, "REFUND", amount, after, orderId, refundNo, "订单退款退回余额");
        log.info("退款已退回会员余额：orderId={} memberId={} amount={} refundNo={}", orderId, memberId, amount, refundNo);
    }

    private static Timestamp secondsFromNow(long seconds) {
        return Timestamp.valueOf(LocalDateTime.now().plusSeconds(seconds));
    }

    private static String newRefundNo() {
        return "R" + UUID.randomUUID().toString().replace("-", "").substring(0, 30);
    }

    private static Map<String, Object> view(long orderId, Object refundNo, Object status, Object amount) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", String.valueOf(orderId));
        out.put("refundNo", refundNo == null ? null : String.valueOf(refundNo));
        out.put("status", status == null ? null : String.valueOf(status));
        out.put("amount", amount == null ? null : String.valueOf(amount));
        return out;
    }
}
