package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * AI 日预算：按币种 + 业务日期原子预占本次调用费用上限，完成后按实际用量结算。
 * 结果未知的调用保留预占待对账；重试逐次计费；并发请求无法合计超过预算。
 */
@Service
class DailyBudgetService {
    private final JdbcTemplate db;

    DailyBudgetService(JdbcTemplate db) { this.db = db; }

    /** 设置某业务日的预算上限（幂等更新金额，不影响已预占额度）。 */
    void setBudget(LocalDate date, String currency, BigDecimal amount) {
        if (amount.signum() < 0) throw new BusinessException(ErrorCode.INVALID, "预算金额不能为负");
        db.update("""
            INSERT INTO ai_daily_budget(business_date,currency,amount,reserved)
            VALUES(?,?,?,0)
            ON DUPLICATE KEY UPDATE amount=VALUES(amount)
            """, date, currency, amount);
    }

    /** 查询单日预算行，未配置返回 null（视为不限额）。 */
    Map<String, Object> budget(LocalDate date, String currency) {
        var rows = db.queryForList("""
            SELECT business_date,currency,amount,reserved FROM ai_daily_budget WHERE business_date=? AND currency=?
            """, date, currency);
        if (rows.isEmpty()) return null;
        return row(rows.get(0));
    }

    /** 近 N 天预算行列表。 */
    List<Map<String, Object>> recent(int days) {
        return db.queryForList("""
            SELECT business_date,currency,amount,reserved FROM ai_daily_budget
            WHERE business_date >= DATE_SUB(CURDATE(), INTERVAL ? DAY)
            ORDER BY business_date DESC, currency
            """, days).stream().map(this::row).toList();
    }

    /** 原子预占：单条条件 UPDATE，并发请求不可能合计超过预算。未配置预算视为不限额。 */
    void reserve(LocalDate date, String currency, BigDecimal estimated) {
        if (estimated.signum() <= 0) return;
        if (budget(date, currency) == null) return;
        int n = db.update("""
            UPDATE ai_daily_budget SET reserved=reserved+?
            WHERE business_date=? AND currency=? AND reserved+?<=amount
            """, estimated, date, currency, estimated);
        if (n != 1) throw new BusinessException(ErrorCode.AI_BUDGET);
    }

    /** 结算：释放预占，按实际费用入账。 */
    void settle(LocalDate date, String currency, BigDecimal reservedAmount, BigDecimal actualCost) {
        db.update("""
            UPDATE ai_daily_budget SET reserved=GREATEST(reserved-?,0)+?
            WHERE business_date=? AND currency=?
            """, reservedAmount, actualCost, date, currency);
    }

    private Map<String, Object> row(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", String.valueOf(r.get("business_date")));
        out.put("currency", r.get("currency"));
        out.put("amount", String.valueOf(r.get("amount")));
        out.put("reserved", String.valueOf(r.get("reserved")));
        return out;
    }
}
