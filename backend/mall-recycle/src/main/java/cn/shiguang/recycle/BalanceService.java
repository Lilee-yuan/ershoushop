package cn.shiguang.recycle;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会员虚拟余额。回收款入账，余额变动必须 balance_log 双写审计（禁止只改余额）。
 */
@Service
class BalanceService {
    private final JdbcTemplate db;

    BalanceService(JdbcTemplate db) { this.db = db; }

    /** 查询余额（无记录视为 0）。 */
    Map<String, Object> balance(long memberId) {
        var rows = db.queryForList("SELECT balance FROM member_balance WHERE member_id=?", memberId);
        BigDecimal bal = rows.isEmpty() ? BigDecimal.ZERO
            : new BigDecimal(String.valueOf(rows.get(0).get("balance")));
        Map<String, Object> out = new HashMap<>();
        out.put("balance", bal);
        return out;
    }

    /** 余额流水（最近 100 条，含备注）。 */
    List<Map<String, Object>> logs(long memberId) {
        return Json.camelRows(db.queryForList(
            "SELECT id,change_type,amount,balance_after,ref_no,remark,created_at FROM balance_log WHERE member_id=? ORDER BY id DESC LIMIT 100",
            memberId));
    }

    /**
     * 入账（回收款结算）。余额累加 + balance_log 双写，同一事务。
     */
    @Transactional
    void credit(long memberId, BigDecimal amount, String changeType, long refId, String refNo) {
        if (amount == null || amount.signum() <= 0) throw new BusinessException(ErrorCode.INVALID);
        // 乐观锁更新余额，无记录则插入。
        int updated = db.update(
            "UPDATE member_balance SET balance=balance+?, version=version+1 WHERE member_id=?",
            amount, memberId);
        if (updated == 0) {
            db.update("INSERT INTO member_balance(member_id,balance,version) VALUES(?,?,1)",
                memberId, amount);
        }
        BigDecimal after = new BigDecimal(String.valueOf(
            db.queryForObject("SELECT balance FROM member_balance WHERE member_id=?",
                Object.class, memberId)));
        db.update("""
            INSERT INTO balance_log(member_id,change_type,amount,balance_after,ref_id,ref_no)
            VALUES(?,?,?,?,?,?)
            """, memberId, changeType, amount, after, refId, refNo);
    }
}
