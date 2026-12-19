package cn.shiguang.ai;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 服装属性标准化：把 LLM 输出的原始值映射到 category_attr_dict 规范值。
 * 匹配顺序：规范值精确 → 同义词表精确 → 规范值包含匹配（取最长）→ 未命中（标记 UNMAPPED，进 REVIEW）。
 * 字典与同义词表管理端可维护。
 */
@Service
class AttrDictionaryService {
    private final JdbcTemplate db;

    AttrDictionaryService(JdbcTemplate db) { this.db = db; }

    /** 某属性的规范候选值（按排序号）。 */
    List<String> canonicalValues(String attrKey) {
        return db.queryForList(
            "SELECT canonical_value FROM category_attr_dict WHERE attr_key=? AND enabled=TRUE ORDER BY sort_no,id",
            attrKey).stream().map(r -> String.valueOf(r.get("canonical_value"))).toList();
    }

    /** 全部字典：attrKey → 候选列表，用于拼 Prompt 候选表。 */
    Map<String, List<String>> all() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (var r : db.queryForList(
                "SELECT attr_key,canonical_value FROM category_attr_dict WHERE enabled=TRUE ORDER BY attr_key,sort_no,id")) {
            out.computeIfAbsent(String.valueOf(r.get("attr_key")), k -> new ArrayList<>())
                    .add(String.valueOf(r.get("canonical_value")));
        }
        return out;
    }

    /** 同义词表（管理端查看）。 */
    List<Map<String, Object>> synonyms() {
        return db.queryForList("SELECT attr_key,synonym,canonical_value FROM attr_synonym ORDER BY attr_key,synonym");
    }

    /** 新增规范值（管理端维护）；已存在则幂等更新排序。 */
    void addCanonical(String attrKey, String canonicalValue, Integer sortNo) {
        if (attrKey == null || attrKey.isBlank() || canonicalValue == null || canonicalValue.isBlank()) {
            throw new cn.shiguang.common.BusinessException(cn.shiguang.common.ErrorCode.INVALID, "attrKey/canonicalValue 不能为空");
        }
        db.update("""
            INSERT INTO category_attr_dict(category_scope,attr_key,canonical_value,sort_no) VALUES('CLOTHING',?,?,?)
            ON DUPLICATE KEY UPDATE sort_no=VALUES(sort_no), enabled=TRUE
            """, attrKey.trim(), canonicalValue.trim(), sortNo == null ? 0 : sortNo);
    }

    /** 新增同义词映射（管理端维护）。 */
    void addSynonym(String attrKey, String synonym, String canonicalValue) {
        if (attrKey == null || attrKey.isBlank() || synonym == null || synonym.isBlank()
                || canonicalValue == null || canonicalValue.isBlank()) {
            throw new cn.shiguang.common.BusinessException(cn.shiguang.common.ErrorCode.INVALID, "同义词与规范值不能为空");
        }
        db.update("""
            INSERT INTO attr_synonym(attr_key,synonym,canonical_value) VALUES(?,?,?)
            ON DUPLICATE KEY UPDATE canonical_value=VALUES(canonical_value)
            """, attrKey.trim(), synonym.trim(), canonicalValue.trim());
    }

    /**
     * 规范化单个值。返回 null 表示未命中字典（调用方标记 UNMAPPED）。
     */
    String normalize(String attrKey, String raw) {
        if (raw == null || raw.isBlank()) return null;
        String v = raw.trim();
        List<String> canonicals = canonicalValues(attrKey);
        for (String c : canonicals) if (c.equalsIgnoreCase(v)) return c;
        for (var r : db.queryForList(
                "SELECT synonym,canonical_value FROM attr_synonym WHERE attr_key=?", attrKey)) {
            if (String.valueOf(r.get("synonym")).equalsIgnoreCase(v)) {
                String target = String.valueOf(r.get("canonical_value"));
                if (canonicals.isEmpty() || canonicals.contains(target)) return target;
            }
        }
        // 包含匹配：取最长的规范值（如“深蓝色”含“深蓝”）。
        String best = null;
        for (String c : canonicals) {
            if (v.contains(c) && (best == null || c.length() > best.length())) best = c;
        }
        return best;
    }
}
