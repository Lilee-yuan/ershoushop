package cn.shiguang.recycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 回收模块内共享的 JSON 序列化器与接口字段命名转换（DB snake_case → 响应 camelCase）。 */
final class Json {
    static final ObjectMapper mapper = new ObjectMapper();
    private Json() {}

    /** JDBC 查询结果的列名为 snake_case，统一转为前端约定的 camelCase 键。 */
    static Map<String, Object> camel(Map<String, Object> row) {
        if (row == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            out.put(camelKey(e.getKey()), e.getValue());
        }
        return out;
    }

    static List<Map<String, Object>> camelRows(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) out.add(camel(row));
        return out;
    }

    static String camelKey(String key) {
        if (key == null) return null;
        // MySQL 返回小写列名，H2 等数据库可能返回大写，统一小写后再转驼峰。
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        if (lower.indexOf('_') < 0) return lower;
        StringBuilder sb = new StringBuilder(lower.length());
        boolean upper = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == '_') { upper = true; continue; }
            sb.append(upper ? Character.toUpperCase(c) : c);
            upper = false;
        }
        return sb.toString();
    }
}
