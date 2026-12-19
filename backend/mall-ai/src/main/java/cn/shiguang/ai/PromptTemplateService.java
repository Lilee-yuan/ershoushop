package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.util.*;
import java.util.regex.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prompt 模板：prompt_template 表驱动，{{变量}} 渲染，按场景+名称取当前生效版本（active 优先，其次最高版本）。
 * 灰度：非生效版本可配置 gray_ratio（0~1），按对象键（如商品 ID）做确定性分桶切流；命中后调用日志记录模板版本。
 */
@Service
class PromptTemplateService {
    private static final Pattern VAR = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_]+)\\s*}}");
    private final JdbcTemplate db;

    PromptTemplateService(JdbcTemplate db) { this.db = db; }

    /** 选中的模板版本（gray=true 表示命中灰度切流）。 */
    record Picked(long id, String scene, String name, int version, String template, boolean gray) {
        String tag() { return scene + "@v" + version + (gray ? "(gray)" : ""); }
    }

    /** 渲染当前生效版本。变量缺失抛业务异常。 */
    String render(String scene, String name, Map<String, String> vars) {
        return apply(pick(scene, name, null), vars);
    }

    /** 渲染（带灰度分流）：同一 routingKey 稳定命中同一版本，便于对比效果。 */
    String render(String scene, String name, Map<String, String> vars, String routingKey) {
        return apply(pick(scene, name, routingKey), vars);
    }

    private String apply(Picked picked, Map<String, String> vars) {
        AiTaskContext.setTemplateVersion(picked.tag());
        return renderTemplate(picked.template, vars);
    }

    /** 版本选择：生效版本为基础；非生效且配置了灰度的最高版本按 routingKey 确定性分桶。 */
    Picked pick(String scene, String name, String routingKey) {
        var rows = db.queryForList("""
            SELECT id,version,template,active,gray_ratio FROM prompt_template
            WHERE scene=? AND name=? ORDER BY version DESC
            """, scene, name);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "Prompt 模板不存在");
        Map<String, Object> active = null;
        Map<String, Object> gray = null;
        for (var r : rows) {
            boolean isActive = asBool(r.get("active"));
            double ratio = r.get("gray_ratio") == null ? 0.0 : ((Number) r.get("gray_ratio")).doubleValue();
            if (isActive && active == null) active = r;
            if (!isActive && ratio > 0 && gray == null) gray = r;
        }
        if (active == null) active = rows.get(0);
        Map<String, Object> chosen = active;
        boolean grayHit = false;
        if (gray != null) {
            double ratio = ((Number) gray.get("gray_ratio")).doubleValue();
            int grayVersion = ((Number) gray.get("version")).intValue();
            if (bucket(routingKey, scene, grayVersion) < Math.min(1.0, ratio)) {
                chosen = gray;
                grayHit = true;
            }
        }
        return new Picked(((Number) chosen.get("id")).longValue(), scene, name,
                ((Number) chosen.get("version")).intValue(), String.valueOf(chosen.get("template")), grayHit);
    }

    /** 取指定版本模板（模板对比接口用），不走灰度。 */
    Picked pickVersion(String scene, String name, int version) {
        var rows = db.queryForList("""
            SELECT id,template FROM prompt_template WHERE scene=? AND name=? AND version=?
            """, scene, name, version);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "Prompt 模板版本不存在：" + scene + " v" + version);
        return new Picked(((Number) rows.get(0).get("id")).longValue(), scene, name, version,
                String.valueOf(rows.get(0).get("template")), false);
    }

    /** 确定性分桶：sha256(routingKey|scene|version) 映射到 [0,1)。routingKey 为空时返回 1（不命中灰度）。 */
    static double bucket(String routingKey, String scene, int version) {
        if (routingKey == null || routingKey.isBlank()) return 1.0;
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((routingKey + "|" + scene + "|" + version).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            long v = ((d[0] & 0xffL) << 24) | ((d[1] & 0xffL) << 16) | ((d[2] & 0xffL) << 8) | (d[3] & 0xffL);
            return (v % 1_000_000L) / 1_000_000.0;
        } catch (Exception e) {
            return 1.0;
        }
    }

    /** 纯函数渲染，便于单测。 */
    static String renderTemplate(String template, Map<String, String> vars) {
        Matcher m = VAR.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String value = vars == null ? null : vars.get(key);
            if (value == null) throw new BusinessException(ErrorCode.INVALID, "模板变量缺失：" + key);
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    List<Map<String, Object>> list(String scene) {
        String sql = "SELECT id,name,version,scene,active,gray_ratio,template,variables FROM prompt_template";
        List<Object> args = new ArrayList<>();
        if (scene != null && !scene.isBlank()) { sql += " WHERE scene=?"; args.add(scene); }
        sql += " ORDER BY scene,name,version DESC";
        return db.queryForList(sql, args.toArray()).stream().map(this::row).toList();
    }

    Map<String, Object> create(String name, String scene, int version, String template, List<String> variables) {
        if (name == null || name.isBlank() || scene == null || scene.isBlank() || template == null
                || template.isBlank() || version < 1) {
            throw new BusinessException(ErrorCode.INVALID, "模板名称/场景/版本/内容不能为空");
        }
        String vars;
        try {
            vars = Json.mapper.writeValueAsString(variables == null ? List.of() : variables);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INVALID, "变量列表无法序列化");
        }
        try {
            db.update("""
                INSERT INTO prompt_template(name,version,scene,template,variables,active)
                VALUES(?,?,?,?,?,FALSE)
                """, name, version, scene, template, vars);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.CONFLICT, "同场景同名同版本模板已存在");
        }
        var rows = db.queryForList("""
            SELECT id,name,version,scene,active,gray_ratio,template,variables FROM prompt_template
            WHERE scene=? AND name=? AND version=?
            """, scene, name, version);
        return row(rows.get(0));
    }

    void update(long id, String template) {
        if (template == null || template.isBlank()) throw new BusinessException(ErrorCode.INVALID, "模板内容不能为空");
        if (db.update("UPDATE prompt_template SET template=? WHERE id=?", template, id) != 1) {
            throw new BusinessException(ErrorCode.MISSING);
        }
    }

    /** 版本生效切换：同场景同名称下仅一个版本生效。 */
    @Transactional
    void activate(long id) {
        var rows = db.queryForList("SELECT scene,name FROM prompt_template WHERE id=?", id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        String scene = String.valueOf(rows.get(0).get("scene"));
        String name = String.valueOf(rows.get(0).get("name"));
        db.update("UPDATE prompt_template SET active=FALSE WHERE scene=? AND name=?", scene, name);
        db.update("UPDATE prompt_template SET active=TRUE WHERE id=?", id);
    }

    /** 设置/取消灰度切流比例（0~1）。仅非生效版本可设置灰度，0 表示关闭灰度。 */
    void updateGray(long id, Double ratio) {
        if (ratio == null || ratio < 0 || ratio > 1) {
            throw new BusinessException(ErrorCode.INVALID, "灰度比例需在 0~1 之间");
        }
        var rows = db.queryForList("SELECT active FROM prompt_template WHERE id=?", id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        if (asBool(rows.get(0).get("active")) && ratio > 0) {
            throw new BusinessException(ErrorCode.INVALID, "当前生效版本无需设置灰度，请先激活其他版本");
        }
        db.update("UPDATE prompt_template SET gray_ratio=? WHERE id=?", new java.math.BigDecimal(String.valueOf(ratio)), id);
    }

    private Map<String, Object> row(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(r.get("id")));
        out.put("name", r.get("name"));
        out.put("version", r.get("version"));
        out.put("scene", r.get("scene"));
        out.put("active", asBool(r.get("active")));
        out.put("grayRatio", r.get("gray_ratio") == null ? "0" : String.valueOf(r.get("gray_ratio")));
        out.put("template", r.get("template"));
        out.put("variables", parseVars(r.get("variables")));
        return out;
    }

    private List<String> parseVars(Object raw) {
        if (raw == null) return List.of();
        try {
            return Json.mapper.readValue(String.valueOf(raw),
                    Json.mapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (Exception e) {
            return List.of();
        }
    }

    private boolean asBool(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return !"0".equals(String.valueOf(o)) && !"false".equalsIgnoreCase(String.valueOf(o));
    }
}
