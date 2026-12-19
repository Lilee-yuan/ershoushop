package cn.shiguang.ai;

import cn.shiguang.common.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** AI 管理接口：链路演示、调用日志、统计、日预算与 Prompt 模板管理。全部需要 ADMIN 角色。 */
@RestController
@RequestMapping("/api/admin/ai")
@NeedLogin("ADMIN")
class AiAdminController {
    /** 演示用 JSON Schema：输入商品属性 JSON → 输出规范 JSON 的结构化输出示例。 */
    private static final Map<String, Object> DEMO_SCHEMA = Map.of(
        "required", List.of("title"),
        "properties", Map.of("title", Map.of("type", "string")));

    private final LlmClient llm;
    private final JdbcTemplate db;
    private final PromptTemplateService templates;
    private final DailyBudgetService budget;

    AiAdminController(LlmClient llm, JdbcTemplate db, PromptTemplateService templates, DailyBudgetService budget) {
        this.llm = llm;
        this.db = db;
        this.templates = templates;
        this.budget = budget;
    }

    // ---------- 链路演示 ----------

    record DemoReq(String scene, List<LlmClient.ChatMessage> messages, Double temperature,
                   Integer maxTokens, Boolean json, Map<String, Object> schema) {}

    /** 演示链路：json=false 普通对话；json=true 结构化输出（默认按 DEMO_SCHEMA 校验）。 */
    @PostMapping("/test/chat")
    Result<?> demo(@RequestBody DemoReq req) {
        if (req.messages() == null || req.messages().isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID, "messages 不能为空");
        }
        String scene = req.scene() == null || req.scene().isBlank() ? "DEMO" : req.scene().trim();
        var request = new LlmClient.ChatRequest(req.messages(), req.temperature(), req.maxTokens());
        if (Boolean.TRUE.equals(req.json())) {
            Map<String, Object> schema = req.schema() != null ? req.schema() : DEMO_SCHEMA;
            return Result.ok(llm.chatJson(scene, request, Map.class, schema));
        }
        return Result.ok(llm.chat(scene, request));
    }

    // ---------- 调用日志与统计 ----------

    @GetMapping("/calls")
    Result<?> calls(@RequestParam(defaultValue = "1") int page,
                    @RequestParam(defaultValue = "20") int size,
                    @RequestParam(required = false) String scene,
                    @RequestParam(required = false) Boolean success) {
        if (page < 1 || size < 1 || size > 100) throw new BusinessException(ErrorCode.INVALID);
        StringBuilder sql = new StringBuilder(
            "SELECT id,created_at,scene,provider,model,prompt_tokens,completion_tokens,cost,currency,duration_ms,success,error_message,mock FROM ai_call_log");
        List<Object> args = new ArrayList<>();
        if (scene != null && !scene.isBlank()) { sql.append(" WHERE scene=?"); args.add(scene); }
        if (success != null) { sql.append(args.isEmpty() ? " WHERE " : " AND ").append("success=?"); args.add(success); }
        sql.append(" ORDER BY id DESC LIMIT ? OFFSET ?");
        args.add(size); args.add((page - 1) * size);
        List<Map<String, Object>> rows = db.queryForList(sql.toString(), args.toArray()).stream().map(r -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(r.get("id")));
            out.put("createdAt", String.valueOf(r.get("created_at")));
            out.put("scene", r.get("scene"));
            out.put("provider", r.get("provider"));
            out.put("model", r.get("model"));
            out.put("promptTokens", r.get("prompt_tokens"));
            out.put("completionTokens", r.get("completion_tokens"));
            out.put("cost", r.get("cost"));
            out.put("currency", r.get("currency"));
            out.put("durationMs", r.get("duration_ms"));
            out.put("success", r.get("success"));
            out.put("errorMessage", r.get("error_message"));
            out.put("mock", r.get("mock"));
            return out;
        }).toList();
        return Result.ok(rows);
    }

    /** 近 N 天按日统计：调用量、成本、成功率。 */
    @GetMapping("/stats/daily")
    Result<?> statsDaily(@RequestParam(defaultValue = "30") int days) {
        if (days < 1 || days > 90) throw new BusinessException(ErrorCode.INVALID);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var r : db.queryForList("""
                SELECT DATE(created_at) AS d, COUNT(*) AS calls, COALESCE(SUM(cost),0) AS cost,
                       SUM(CASE WHEN success THEN 1 ELSE 0 END) AS ok
                FROM ai_call_log
                WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY)
                GROUP BY DATE(created_at) ORDER BY d
                """, days)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("date", String.valueOf(r.get("d")));
            out.put("calls", r.get("calls"));
            out.put("cost", String.valueOf(r.get("cost")));
            out.put("successRate", rate(r.get("calls"), r.get("ok")));
            rows.add(out);
        }
        return Result.ok(rows);
    }

    /** 按场景聚合：调用量、成本、成功率。 */
    @GetMapping("/stats/scene")
    Result<?> statsScene() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var r : db.queryForList("""
                SELECT scene, COUNT(*) AS calls, COALESCE(SUM(cost),0) AS cost,
                       SUM(CASE WHEN success THEN 1 ELSE 0 END) AS ok
                FROM ai_call_log GROUP BY scene ORDER BY calls DESC
                """)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("scene", r.get("scene"));
            out.put("calls", r.get("calls"));
            out.put("cost", String.valueOf(r.get("cost")));
            out.put("successRate", rate(r.get("calls"), r.get("ok")));
            rows.add(out);
        }
        return Result.ok(rows);
    }

    private String rate(Object calls, Object ok) {
        long c = ((Number) calls).longValue();
        long o = ((Number) ok).longValue();
        if (c == 0) return "0";
        return String.format("%.2f", o * 100.0 / c);
    }

    // ---------- 日预算 ----------

    @GetMapping("/budget")
    Result<?> budget(@RequestParam(required = false) String date,
                     @RequestParam(defaultValue = "CNY") String currency) {
        if (date != null && !date.isBlank()) {
            try {
                return Result.ok(budget.budget(LocalDate.parse(date), currency));
            } catch (DateTimeParseException e) {
                throw new BusinessException(ErrorCode.INVALID, "日期格式应为 yyyy-MM-dd");
            }
        }
        return Result.ok(budget.recent(7));
    }

    record BudgetReq(String date, String currency, String amount) {}

    @PostMapping("/budget")
    Result<?> setBudget(@RequestBody BudgetReq req) {
        if (req.amount() == null || req.amount().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID, "预算金额不能为空");
        }
        LocalDate d;
        try {
            d = req.date() == null || req.date().isBlank() ? LocalDate.now() : LocalDate.parse(req.date());
        } catch (DateTimeParseException e) {
            throw new BusinessException(ErrorCode.INVALID, "日期格式应为 yyyy-MM-dd");
        }
        String currency = req.currency() == null || req.currency().isBlank() ? "CNY" : req.currency().toUpperCase();
        budget.setBudget(d, currency, new BigDecimal(req.amount()));
        return Result.ok(budget.budget(d, currency));
    }

    // ---------- Prompt 模板管理 ----------

    @GetMapping("/prompts")
    Result<?> prompts(@RequestParam(required = false) String scene) {
        return Result.ok(templates.list(scene));
    }

    record PromptReq(String name, String scene, Integer version, String template, List<String> variables) {}

    @PostMapping("/prompts")
    Result<?> createPrompt(@RequestBody PromptReq req) {
        return Result.ok(templates.create(req.name(), req.scene(),
                req.version() == null ? 1 : req.version(), req.template(), req.variables()));
    }

    @PutMapping("/prompts/{id}")
    Result<?> updatePrompt(@PathVariable long id, @RequestBody PromptReq req) {
        templates.update(id, req.template());
        return Result.ok(null);
    }

    @PostMapping("/prompts/{id}/activate")
    Result<?> activatePrompt(@PathVariable long id) {
        templates.activate(id);
        return Result.ok(null);
    }

    record GrayReq(Double ratio) {}

    /** 灰度切流配置：非生效版本按比例（0~1）对对象键确定性分流。 */
    @PostMapping("/prompts/{id}/gray")
    Result<?> grayPrompt(@PathVariable long id, @RequestBody GrayReq req) {
        templates.updateGray(id, req.ratio());
        return Result.ok(templates.list(null));
    }

    /** 调用日志增加模板版本字段展示。 */
    @GetMapping("/calls/prompt-versions")
    Result<?> promptVersions() {
        return Result.ok(db.queryForList("""
            SELECT prompt_version, COUNT(*) AS calls, SUM(CASE WHEN success THEN 1 ELSE 0 END) AS ok
            FROM ai_call_log WHERE prompt_version IS NOT NULL GROUP BY prompt_version ORDER BY calls DESC
            """));
    }
}
