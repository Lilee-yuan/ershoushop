package cn.shiguang.recycle;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会员余额提现：申请即从余额扣减并写 balance_log（WITHDRAW 负数金额），运营审核后线下/渠道打款完成（PAID）；
 * 驳回（REJECTED）原路退回余额并写 balance_log（ADJUST 正数金额）。全流程双写余额流水，可审计。
 */
@Service
class WithdrawService {
    private static final BigDecimal MIN = new BigDecimal("1.00");
    private static final BigDecimal MAX = new BigDecimal("50000.00");
    private static final Set<String> TYPES = Set.of("WECHAT", "ALIPAY", "BANK");
    private final JdbcTemplate db;

    WithdrawService(JdbcTemplate db) { this.db = db; }

    @Transactional
    Map<String, Object> apply(Identity user, BigDecimal amount, String accountType, String accountInfo) {
        if (amount == null) throw new BusinessException(ErrorCode.INVALID, "请填写提现金额");
        if (amount.stripTrailingZeros().scale() > 2) throw new BusinessException(ErrorCode.INVALID, "提现金额最多保留两位小数");
        amount = amount.setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(MIN) < 0) throw new BusinessException(ErrorCode.INVALID, "单笔提现金额不能低于 ¥1.00");
        if (amount.compareTo(MAX) > 0) throw new BusinessException(ErrorCode.INVALID, "单笔提现金额不能超过 ¥50000.00");
        String type = accountType == null ? "" : accountType.trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(type)) throw new BusinessException(ErrorCode.INVALID, "请选择收款方式（微信/支付宝/银行卡）");
        String info = accountInfo == null ? "" : accountInfo.trim();
        if (info.length() < 2 || info.length() > 150) throw new BusinessException(ErrorCode.INVALID, "请填写收款账号信息（2～150 字）");

        var bal = db.queryForList("SELECT balance FROM member_balance WHERE member_id=? FOR UPDATE", user.id());
        BigDecimal available = bal.isEmpty() ? BigDecimal.ZERO
                : new BigDecimal(String.valueOf(bal.get(0).get("balance")));
        if (available.compareTo(amount) < 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "余额不足：当前可提现余额 ¥"
                    + available.setScale(2, RoundingMode.HALF_UP) + "，申请提现 ¥" + amount.toPlainString());
        }
        String withdrawNo = "W" + System.currentTimeMillis() + String.format("%04d", (int) (Math.random() * 10000));
        int deducted = db.update(
                "UPDATE member_balance SET balance=balance-?, version=version+1 WHERE member_id=? AND balance>=?",
                amount, user.id(), amount);
        if (deducted != 1) throw new BusinessException(ErrorCode.CONFLICT, "余额不足，请刷新后重试");
        db.update("""
            INSERT INTO withdraw_request(member_id,withdraw_no,amount,account_type,account_info,status)
            VALUES(?,?,?,?,?,'REQUESTED')
            """, user.id(), withdrawNo, amount, type, info);
        Long id = db.queryForObject("SELECT id FROM withdraw_request WHERE withdraw_no=?", Long.class, withdrawNo);
        BigDecimal after = balanceOf(user.id());
        db.update("""
            INSERT INTO balance_log(member_id,change_type,amount,balance_after,ref_id,ref_no,remark)
            VALUES(?,?,?,?,?,?,?)
            """, user.id(), "WITHDRAW", amount.negate(), after, id, withdrawNo, "余额提现申请（" + typeText(type) + "）");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("withdrawNo", withdrawNo);
        out.put("amount", amount.toPlainString());
        out.put("accountType", type);
        out.put("accountInfo", info);
        out.put("status", "REQUESTED");
        out.put("balanceAfter", after.toPlainString());
        return out;
    }

    List<Map<String, Object>> myList(Identity user) {
        return Json.camelRows(db.queryForList("""
            SELECT id,withdraw_no,amount,account_type,account_info,status,remark,handled_at,created_at
            FROM withdraw_request WHERE member_id=? ORDER BY id DESC LIMIT 50
            """, user.id()));
    }

    Map<String, Object> adminList(String status, int page, int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 50) size = 20;
        String st = status == null ? null : status.trim().toUpperCase(Locale.ROOT);
        if (st != null && !st.isEmpty() && !Set.of("REQUESTED", "PAID", "REJECTED").contains(st)) {
            throw new BusinessException(ErrorCode.INVALID, "未知的提现状态");
        }
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (st != null && !st.isEmpty()) { where.append(" AND w.status=?"); args.add(st); }
        long total = db.queryForObject("SELECT COUNT(*) FROM withdraw_request w" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        List<Map<String, Object>> items = Json.camelRows(db.queryForList("""
            SELECT w.id,w.member_id,m.nickname AS member_nickname,m.phone AS member_phone,w.withdraw_no,w.amount,
                   w.account_type,w.account_info,w.status,w.remark,w.handled_at,w.created_at
            FROM withdraw_request w LEFT JOIN member m ON m.id=w.member_id
            """ + where + " ORDER BY w.id DESC LIMIT ? OFFSET ?", pageArgs.toArray()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    @Transactional
    Map<String, Object> approve(long operatorId, long id, String remark) {
        Map<String, Object> r = lockRequest(id);
        if (!"REQUESTED".equals(String.valueOf(r.get("status")))) {
            throw new BusinessException(ErrorCode.CONFLICT, "该提现申请已处理，不能重复操作");
        }
        String note = remark == null ? null : remark.trim();
        if (note != null && note.isEmpty()) note = null;
        if (note != null && note.length() > 255) note = note.substring(0, 255);
        db.update("""
            UPDATE withdraw_request SET status='PAID', operator_id=?, remark=?, handled_at=NOW()
            WHERE id=? AND status='REQUESTED'
            """, operatorId, note, id);
        return view(r, "PAID", note);
    }

    @Transactional
    Map<String, Object> reject(long operatorId, long id, String remark) {
        Map<String, Object> r = lockRequest(id);
        if (!"REQUESTED".equals(String.valueOf(r.get("status")))) {
            throw new BusinessException(ErrorCode.CONFLICT, "该提现申请已处理，不能重复操作");
        }
        String note = remark == null || remark.trim().isEmpty() ? "提现申请未通过审核" : remark.trim();
        if (note.length() > 255) note = note.substring(0, 255);
        long memberId = ((Number) r.get("member_id")).longValue();
        BigDecimal amount = new BigDecimal(String.valueOf(r.get("amount")));
        db.update("""
            UPDATE withdraw_request SET status='REJECTED', operator_id=?, remark=?, handled_at=NOW()
            WHERE id=? AND status='REQUESTED'
            """, operatorId, note, id);
        int updated = db.update(
                "UPDATE member_balance SET balance=balance+?, version=version+1 WHERE member_id=?", amount, memberId);
        if (updated == 0) {
            db.update("INSERT INTO member_balance(member_id,balance,version) VALUES(?,?,1)", memberId, amount);
        }
        BigDecimal after = balanceOf(memberId);
        db.update("""
            INSERT INTO balance_log(member_id,change_type,amount,balance_after,ref_id,ref_no,remark)
            VALUES(?,?,?,?,?,?,?)
            """, memberId, "ADJUST", amount, after, id, r.get("withdraw_no"), "提现驳回退回余额");
        return view(r, "REJECTED", note);
    }

    private Map<String, Object> lockRequest(long id) {
        var rows = db.queryForList("""
            SELECT id,member_id,withdraw_no,amount,account_type,account_info,status
            FROM withdraw_request WHERE id=? FOR UPDATE
            """, id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        return rows.get(0);
    }

    private BigDecimal balanceOf(long memberId) {
        var rows = db.queryForList("SELECT balance FROM member_balance WHERE member_id=?", memberId);
        return rows.isEmpty() ? BigDecimal.ZERO : new BigDecimal(String.valueOf(rows.get(0).get("balance")));
    }

    private static String typeText(String type) {
        return switch (type) {
            case "WECHAT" -> "微信";
            case "ALIPAY" -> "支付宝";
            case "BANK" -> "银行卡";
            default -> type;
        };
    }

    private static Map<String, Object> view(Map<String, Object> r, String status, String remark) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(r.get("id")));
        out.put("withdrawNo", r.get("withdraw_no"));
        out.put("amount", String.valueOf(r.get("amount")));
        out.put("accountType", r.get("account_type"));
        out.put("accountInfo", r.get("account_info"));
        out.put("status", status);
        out.put("remark", remark);
        return out;
    }
}
