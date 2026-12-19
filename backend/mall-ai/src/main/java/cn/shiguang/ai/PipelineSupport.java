package cn.shiguang.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;

/** 管线步骤共用的工具方法：编号生成、文本规范化、根分类查询、价格换算。 */
final class PipelineSupport {
    private PipelineSupport() {}

    /** 业务编号：前缀 + 时间戳 + 4 位随机数（与会话内既有草稿编号风格一致）。 */
    static String code(String prefix) {
        return prefix + System.currentTimeMillis() + String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
    }

    /** 去首尾空白、全角转半角（ASCII 可见字符）、连续空白折叠为单空格。 */
    static String normalizeText(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder(raw.length());
        for (char c : raw.trim().toCharArray()) {
            if (c == '\u3000') sb.append(' ');
            else if (c >= '\uFF01' && c <= '\uFF5E') sb.append((char) (c - 0xFEE0));
            else sb.append(c);
        }
        String s = sb.toString().replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s;
    }

    /** 找根分类：按名称匹配，找不到时回退到 id=1。 */
    static long rootCategoryId(JdbcTemplate db, String name) {
        var rows = db.queryForList("SELECT id FROM category WHERE name=? ORDER BY id LIMIT 1", name);
        return rows.isEmpty() ? 1L : ((Number) rows.get(0).get("id")).longValue();
    }

    /** 根分类下的子分类；无子分类时返回根自身。 */
    static List<Map<String, Object>> leafCategories(JdbcTemplate db, long rootId) {
        var rows = db.queryForList("SELECT id,name FROM category WHERE parent_id=? ORDER BY id", rootId);
        if (rows.isEmpty()) rows = db.queryForList("SELECT id,name FROM category WHERE id=?", rootId);
        return rows;
    }

    /** 草稿参考售价：定价依据（如图书标价）的 35%，缺省 39.80，保留两位小数、最低 1.00。 */
    static BigDecimal draftSalePrice(BigDecimal listPrice) {
        BigDecimal p = listPrice == null || listPrice.signum() <= 0
                ? new BigDecimal("39.80") : listPrice.multiply(new BigDecimal("0.35"));
        p = p.setScale(2, RoundingMode.HALF_UP);
        return p.compareTo(BigDecimal.ONE) < 0 ? new BigDecimal("1.00") : p;
    }
}
