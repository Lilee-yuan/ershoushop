package cn.shiguang.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 脚本化 mock：无 Key 时全链路可演示。
 * chat 回显内容；chatJson 按 schema 生成占位 JSON 保证校验通过：
 * 优先取属性定义里的 default / enum 首项 / examples 首项。
 * 联调测试钩子：最后一条消息含 [mock-low-confidence] 或 [mock-low-confidence:color,brand] 时，
 * 对应数值型置信度字段返回 0.35（用于验证低置信 REVIEW 流程）。
 */
@Component
@ConditionalOnProperty(name = "ai.mock", havingValue = "true")
class MockLlmClient extends AbstractLlmClient {
    private static final Pattern LOW_CONF = Pattern.compile("\\[mock-low-confidence(?::([a-zA-Z0-9_,]+))?]");
    private final AiCallLogger logger;

    MockLlmClient(SensitiveWordFilter filter, AiCallLogger logger) {
        super(filter);
        this.logger = logger;
    }

    @Override
    ChatResponse doChat(String scene, ChatRequest request) {
        String last = request.messages().isEmpty() ? ""
                : request.messages().get(request.messages().size() - 1).content();
        if ("PRICE_REPORT".equals(scene)) {
            String markdown = buildPriceReport(request);
            int pt = Math.max(1, markdown.length() / 4);
            logger.log(new AiCallLogger.Entry(scene, "mock", "mock-model", pt, 480, BigDecimal.ZERO, "CNY", 1, true, null, true));
            return new ChatResponse(markdown, pt, 480, "mock", "mock-model", BigDecimal.ZERO, "CNY");
        }
        String content = "【mock】场景 " + scene + "：" + (last == null ? "" : last);
        if (content.length() > 500) content = content.substring(0, 500);
        int pt = Math.max(1, content.length() / 4);
        logger.log(new AiCallLogger.Entry(scene, "mock", "mock-model", pt, 1, BigDecimal.ZERO, "CNY", 1, true, null, true));
        return new ChatResponse(content, pt, 1, "mock", "mock-model", BigDecimal.ZERO, "CNY");
    }

    @Override
    ChatResponse doChatJson(String scene, ChatRequest request, Map<String, Object> schema) {
        Set<String> lowConfidenceFields = lowConfidenceFields(request);
        ObjectNode out;
        JsonNode facts = extractFacts(request);
        if (facts != null && scene != null && scene.startsWith("GOODS_TITLE")) {
            out = fabricateTitle(scene, facts);
        } else if (facts != null && scene != null && scene.startsWith("GOODS_DESC")) {
            out = fabricateDesc(scene, facts);
        } else if (facts != null && "GOODS_ATTR_FILL".equals(scene)) {
            out = fabricateAttrFill(facts, lowConfidenceFields);
        } else if (facts != null && "PRICE_ANOMALY".equals(scene)) {
            out = fabricatePriceAnomaly(facts);
        } else {
            out = fabricate(schema, lowConfidenceFields);
        }
        String content = out.toString();
        int pt = Math.max(1, content.length() / 4);
        logger.log(new AiCallLogger.Entry(scene, "mock", "mock-model", pt, 1, BigDecimal.ZERO, "CNY", 1, true, null, true));
        return new ChatResponse(content, pt, 1, "mock", "mock-model", BigDecimal.ZERO, "CNY");
    }

    private static final String FACTS_MARK = "事实数据：";
    private static final String[] DESC_FILLERS = {
        "下单前请仔细查看商品实拍图与品相说明。",
        "二手商品可能存在正常使用与阅读痕迹，具体以实物为准。",
        "如有疑问可在下单前咨询客服确认细节。"
    };

    /** 从最后一条消息中提取模板末尾的事实数据 JSON（模板以「事实数据：{{facts}}」结尾）。 */
    private static JsonNode extractFacts(ChatRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) return null;
        String last = request.messages().get(request.messages().size() - 1).content();
        if (last == null) return null;
        int idx = last.lastIndexOf(FACTS_MARK);
        if (idx < 0) return null;
        JsonNode n = Json.read(last.substring(idx + FACTS_MARK.length()).trim());
        return n != null && n.isObject() ? n : null;
    }

    private static String txt(JsonNode node, String key) {
        JsonNode n = node.get(key);
        if (n == null || n.isNull()) return null;
        String s = n.asText().trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return null;
    }

    /** 标题生成 mock：图书=品相｜书名｜版本信息（≤30字）；服装=品牌 品类 颜色 材质 尺码（≤30字）。 */
    private static ObjectNode fabricateTitle(String scene, JsonNode facts) {
        ObjectNode out = Json.mapper.createObjectNode();
        ArrayNode used = out.putArray("used_fields");
        ArrayNode claims = out.putArray("claims");
        String title;
        if ("GOODS_TITLE_BOOK".equals(scene)) {
            String grade = txt(facts, "gradeLabel");
            String bookTitle = firstNonBlank(txt(facts, "bookTitle"), txt(facts, "title"), "待补录图书");
            List<String> parts = new ArrayList<>();
            if (grade != null) { parts.add(grade); used.add("grade"); }
            parts.add(bookTitle); used.add("bookTitle");
            String edition = txt(facts, "edition");
            String publisher = txt(facts, "publisher");
            String extra = edition != null ? edition : publisher;
            if (extra != null && String.join("｜", parts).length() + 1 + extra.length() <= 30) {
                parts.add(extra);
                used.add(edition != null ? "edition" : "publisher");
                if (edition != null) {
                    ObjectNode c = claims.addObject();
                    c.put("type", "EDITION");
                    c.put("text", edition);
                }
            }
            title = String.join("｜", parts);
        } else {
            String[] keys = {"brand", "kind", "color", "material", "size"};
            List<String> parts = new ArrayList<>();
            for (String k : keys) {
                String v = txt(facts, k);
                boolean known = v != null;
                if (!known) v = "待补充";
                if ("size".equals(k) && known) v = v + "码";
                parts.add(v);
                if (known) used.add(k);
            }
            String grade = txt(facts, "gradeLabel");
            String base = String.join(" ", parts);
            if (grade != null && base.length() + 1 + grade.length() <= 30) {
                base = base + " " + grade;
                used.add("grade");
            }
            title = base;
            String material = txt(facts, "material");
            if (material != null) {
                ObjectNode c = claims.addObject();
                c.put("type", "MATERIAL");
                c.put("text", material);
            }
        }
        if (title.length() > 30) title = title.substring(0, 30);
        out.put("title", title);
        return out;
    }

    /** 描述生成 mock：只使用事实数据，缺失项写「待补充」，瑕疵如实披露，字数收敛到 150~250。 */
    private static ObjectNode fabricateDesc(String scene, JsonNode facts) {
        ObjectNode out = Json.mapper.createObjectNode();
        ArrayNode used = out.putArray("used_fields");
        StringBuilder sb = new StringBuilder();
        String grade = txt(facts, "gradeLabel");
        String flaw = txt(facts, "flawDesc");
        String verified = txt(facts, "verifiedText");
        if ("GOODS_DESC_BOOK".equals(scene)) {
            String bookTitle = firstNonBlank(txt(facts, "bookTitle"), txt(facts, "title"), "待补录图书");
            String author = txt(facts, "author");
            String publisher = txt(facts, "publisher");
            String edition = txt(facts, "edition");
            sb.append("《").append(bookTitle).append("》");
            if (author != null) { sb.append("由").append(author).append("著"); used.add("author"); }
            else sb.append("作者信息待补充");
            sb.append("，");
            if (publisher != null) { sb.append(publisher).append("出版"); used.add("publisher"); }
            else sb.append("出版社待补充");
            if (edition != null) { sb.append("（").append(edition).append("）"); used.add("edition"); }
            sb.append("。本品为").append(grade == null ? "品相待补充" : grade).append("二手图书。");
            if (grade != null) used.add("grade");
            sb.append("瑕疵披露：").append(flaw == null ? "待补充，请以商品实物图为准" : flaw).append("。");
            if (flaw != null) used.add("flawDesc");
            if (verified != null) { sb.append("已核实信息：").append(verified).append("。"); used.add("verifiedText"); }
            sb.append("笔记与附件情况：待补充（以实物核验为准）。");
            sb.append("说明：本描述仅依据已录入的商品事实整理，缺失信息以“待补充”标注，未核实的情况不作承诺。");
        } else {
            String brand = txt(facts, "brand"), kind = txt(facts, "kind"), color = txt(facts, "color");
            String material = txt(facts, "material"), size = txt(facts, "size");
            sb.append(brand == null ? "品牌待补充" : brand).append(" ");
            sb.append(kind == null ? "品类待补充" : kind);
            sb.append("，颜色").append(color == null ? "待补充" : color);
            sb.append("，材质").append(material == null ? "待补充" : material);
            sb.append("，尺码").append(size == null ? "待补充" : size).append("。");
            if (brand != null) used.add("brand");
            if (kind != null) used.add("kind");
            if (color != null) used.add("color");
            if (material != null) used.add("material");
            if (size != null) used.add("size");
            sb.append("本品为单件二手服装，仅此一件，品相").append(grade == null ? "待补充" : grade).append("。");
            if (grade != null) used.add("grade");
            sb.append("瑕疵披露：").append(flaw == null ? "待补充，请以商品实物图为准" : flaw).append("。");
            if (flaw != null) used.add("flawDesc");
            sb.append("说明：本描述仅依据已录入的商品事实整理，缺失信息以“待补充”标注，未核实的情况不作承诺。");
        }
        // 测试钩子：输入 mockClaim 让 mock 在描述中写入一条待核实主张（验证未核实赠品/奖项/材质拦截）。
        String hookClaim = txt(facts, "hookClaim");
        if (hookClaim != null) {
            sb.append("特别说明：").append(hookClaim).append("。");
            used.add("hookClaim");
        }
        int i = 0;
        while (sb.length() < 150 && i < DESC_FILLERS.length * 3) {
            sb.append(DESC_FILLERS[i % DESC_FILLERS.length]);
            i++;
        }
        String desc = sb.toString();
        if (desc.length() > 250) desc = desc.substring(0, 250);
        out.put("desc", desc);
        return out;
    }

    /** 属性补全 mock：按缺失属性给出候选规范值与置信度（被 mock-low-confidence 命中的字段降为 0.55）。 */
    private static ObjectNode fabricateAttrFill(JsonNode facts, Set<String> lowConfidenceFields) {
        ObjectNode out = Json.mapper.createObjectNode();
        ObjectNode candidates = out.putObject("candidates");
        ObjectNode confidences = out.putObject("confidences");
        ObjectNode evidence = out.putObject("evidence");
        JsonNode missing = facts.path("missingAttrs");
        JsonNode pool = facts.path("candidates");
        if (missing.isArray()) {
            for (JsonNode m : missing) {
                String key = m.asText();
                String cand = pool.path(key).asText(null);
                if (cand == null || cand.isBlank() || "待补充".equals(cand)) continue;
                double conf = lowConfidenceFields.contains(key.toLowerCase(Locale.ROOT)) ? 0.55 : 0.86;
                candidates.put(key, cand);
                confidences.put(key, conf);
                evidence.put(key, "依据商品图片与已知属性推断（mock）");
            }
        }
        return out;
    }

    /** L3 异常识别 mock：只做辅助标记（hook 注入或成本缺失时判异常），其余判正常；不参与任何价格计算。 */
    private static ObjectNode fabricatePriceAnomaly(JsonNode facts) {
        ObjectNode out = Json.mapper.createObjectNode();
        boolean hook = facts.path("mockAnomaly").asBoolean(false);
        boolean costAvailable = facts.path("costAvailable").asBoolean(true);
        boolean anomaly = hook || !costAvailable;
        ArrayNode flags = out.putArray("flags");
        String severity, reason, analysis;
        if (hook) {
            severity = "HIGH";
            flags.add("FACTOR_CONFLICT");
            flags.add("TREND_JUMP");
            reason = "价格趋势与因子存在冲突（mock 异常信号注入），需人工核对成本、销量与统计区间";
            analysis = "转人工复核后再决定是否调价";
        } else if (!costAvailable) {
            severity = "MEDIUM";
            flags.add("COST_MISSING");
            reason = "缺少回收成本，无法验证规则基准价与最低毛利";
            analysis = "补齐成本批次后重新试算";
        } else {
            severity = "NONE";
            reason = "建议调价相对现价的偏差在阈值内，价格趋势与成本、销量因子匹配，未发现异常";
            analysis = "可按确定性层建议执行并持续观察销量变化";
        }
        out.put("anomaly", anomaly);
        out.put("severity", severity);
        out.put("reason", reason);
        out.put("analysis", analysis);
        return out;
    }

    private static String factsText(JsonNode n, String... path) {
        JsonNode cur = n;
        for (String p : path) {
            if (cur == null || cur.isMissingNode() || cur.isNull()) return null;
            cur = cur.get(p);
        }
        if (cur == null || cur.isNull()) return null;
        String s = cur.asText();
        return s == null || s.isBlank() ? null : s;
    }

    /** L3 策略周报 mock：按事实数据中的统计数字拼装 Markdown，保证可读且不编造数字。 */
    private static String buildPriceReport(ChatRequest request) {
        JsonNode f = extractFacts(request);
        String period = "";
        if (request.messages() != null && !request.messages().isEmpty()) {
            String last = request.messages().get(request.messages().size() - 1).content();
            if (last != null) {
                int i = last.indexOf("周期：");
                if (i >= 0) {
                    int j = last.indexOf('\n', i);
                    period = (j > i ? last.substring(i + 3, j) : last.substring(i + 3)).trim();
                }
            }
        }
        String applied = nvl(factsText(f, "tasks", "applied"), "0");
        String total = nvl(factsText(f, "tasks", "total"), "0");
        String pending = nvl(factsText(f, "tasks", "pending"), "0");
        String manual = nvl(factsText(f, "tasks", "manualReview"), "0");
        String slow = nvl(factsText(f, "tasks", "slowMoving"), "0");
        String hot = nvl(factsText(f, "tasks", "hotSale"), "0");
        String ignored = nvl(factsText(f, "tasks", "ignored"), "0");
        String chCount = nvl(factsText(f, "changes", "count"), "0");
        String chUp = nvl(factsText(f, "changes", "up"), "0");
        String chDown = nvl(factsText(f, "changes", "down"), "0");
        String avgUp = nvl(factsText(f, "changes", "avgUpRate"), "0");
        String avgDown = nvl(factsText(f, "changes", "avgDownRate"), "0");
        String chManual = nvl(factsText(f, "changes", "manual"), "0");
        String q1 = nvl(factsText(f, "sales", "thisWeekQty"), "0");
        String a1 = nvl(factsText(f, "sales", "thisWeekAmount"), "0");
        String q0 = nvl(factsText(f, "sales", "lastWeekQty"), "0");
        String wow = nvl(factsText(f, "sales", "wowQtyRate"), "N/A");
        String snapDate = nvl(factsText(f, "inventory", "snapshotDate"), "无快照");
        String stock = nvl(factsText(f, "inventory", "totalStock"), "0");
        String slowStock = nvl(factsText(f, "inventory", "slowStock"), "0");
        String sales90 = nvl(factsText(f, "inventory", "sales90d"), "0");
        String turnover = nvl(factsText(f, "inventory", "turnover"), "0");
        String anomalies = nvl(factsText(f, "anomalies", "count"), "0");
        boolean btAvailable = f != null && f.path("backtest").path("available").asBoolean(false);
        boolean btPassed = f != null && f.path("backtest").path("passed").asBoolean(false);
        String coverage = nvl(factsText(f, "backtest", "coverage"), "N/A");
        String modelMape = nvl(factsText(f, "backtest", "modelMape"), "N/A");
        String ruleMape = nvl(factsText(f, "backtest", "ruleMape"), "N/A");
        String autoEnabled = f != null && f.path("backtest").path("autoEnabled").asBoolean(false) ? "已开启" : "未开启（仅试算）";

        StringBuilder sb = new StringBuilder();
        sb.append("# 定价策略周报（").append(period).append("）\n\n");
        sb.append("## 本周概览\n");
        sb.append("- 调价单共 ").append(total).append(" 单：已生效 ").append(applied).append(" 单，试算待启用 ").append(pending)
          .append(" 单，转人工 ").append(manual).append(" 单，已忽略 ").append(ignored).append(" 单。\n");
        sb.append("- 生效调价中滞销折价 ").append(slow).append(" 单、热销上浮 ").append(hot).append(" 单。\n");
        sb.append("- 本周净销量 ").append(q1).append(" 件，销售额 ¥").append(a1).append("（上周 ").append(q0)
          .append(" 件，销量环比 ").append(wow).append("）。\n");
        sb.append("- 自动执行开关：").append(autoEnabled).append("。\n\n");
        sb.append("## 调价执行分析\n");
        sb.append("- 价格变更 ").append(chCount).append(" 次：上调 ").append(chUp).append(" 次（平均 +").append(pctText(avgUp))
          .append("），下调 ").append(chDown).append(" 次（平均 -").append(pctText(avgDown)).append("），人工改价 ").append(chManual).append(" 次。\n");
        sb.append("- 所有调价均由规则层与统计层确定性计算，模型仅做异常复核标记；最低毛利与每日累计 15% 限幅已生效。\n\n");
        sb.append("## 销售与库存周转\n");
        sb.append("- 最近因子快照（").append(snapDate).append("）：总库存 ").append(stock).append(" 件，其中库龄超过 90 天 ").append(slowStock)
          .append(" 件；近 90 天净销量 ").append(sales90).append(" 件，周转率 ").append(turnover).append("。\n");
        sb.append("- 库龄超过 90 天的库存继续按每满 30 天折价 5%（下限 0.6）消化。\n\n");
        sb.append("## 异常与风险\n");
        sb.append("- AI 异常与转人工待处理 ").append(anomalies).append(" 条，异常单不会自动改价，需在异常单中采纳/忽略/改价。\n");
        if (btAvailable) {
            sb.append("- 回测：").append(btPassed ? "通过" : "未通过").append("，覆盖率 ").append(pctText(coverage))
              .append("，统计层 MAPE ").append(pctText(modelMape)).append("，纯规则 MAPE ").append(pctText(ruleMape)).append("。\n\n");
        } else {
            sb.append("- 回测：尚未运行，建议先运行回测再开启自动执行。\n\n");
        }
        sb.append("## 下周建议\n");
        sb.append("- 对库龄超过 90 天的滞销库存优先安排折价清理，关注折价后的动销与库存周转改善。\n");
        sb.append("- 对热销款保持不超过 10% 的上浮并关注补货；回收端对积压 ISBN 下调回收系数、热销款适度上调。\n");
        sb.append("- 异常单（偏差超过 30%、最低毛利不足、模型标记异常）逐单复核后再决定是否采纳。\n");
        return sb.toString();
    }

    private static String nvl(String v, String def) { return v == null || v.isBlank() ? def : v; }

    private static String pctText(String rate) {
        try {
            return new BigDecimal(rate).multiply(new BigDecimal("100")).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString() + "%";
        } catch (Exception e) {
            return rate;
        }
    }

    private static Set<String> lowConfidenceFields(ChatRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) return Set.of();
        String last = request.messages().get(request.messages().size() - 1).content();
        if (last == null) return Set.of();
        Matcher m = LOW_CONF.matcher(last);
        if (!m.find()) return Set.of();
        String fields = m.group(1);
        if (fields == null || fields.isBlank()) return Set.of("*");
        return new HashSet<>(Arrays.asList(fields.toLowerCase(Locale.ROOT).split(",")));
    }

    /** 按 schema 生成占位 JSON（支持一层 properties 的 type/enum/default/examples），保证通过校验。 */
    private static ObjectNode fabricate(Map<String, Object> schema, Set<String> lowConfidenceFields) {
        ObjectNode out = Json.mapper.createObjectNode();
        if (schema != null && schema.get("properties") instanceof Map<?, ?> props) {
            for (var e : props.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (e.getValue() instanceof Map<?, ?> def) {
                    if (def.containsKey("default")) {
                        out.set(key, Json.mapper.valueToTree(def.get("default")));
                    } else {
                        String type = def.get("type") == null ? "string" : String.valueOf(def.get("type"));
                        switch (type) {
                            case "number" -> out.put(key, 1);
                            case "boolean" -> out.put(key, true);
                            case "array" -> out.putArray(key);
                            case "object" -> {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> nested = def.get("properties") instanceof Map<?, ?> p
                                        ? (Map<String, Object>) p : null;
                                out.set(key, nested == null ? Json.mapper.createObjectNode() : fabricate(Map.of("properties", nested), Set.of()));
                            }
                            default -> {
                                if (def.get("enum") instanceof Collection<?> en && !en.isEmpty()) {
                                    out.put(key, String.valueOf(en.iterator().next()));
                                } else if (def.get("examples") instanceof Collection<?> ex && !ex.isEmpty()) {
                                    out.put(key, String.valueOf(ex.iterator().next()));
                                } else {
                                    out.put(key, "示例值");
                                }
                            }
                        }
                    }
                }
            }
        }
        // 测试钩子：指定字段置信度压低，其余保持默认。
        if (!lowConfidenceFields.isEmpty()) {
            List<String> names = new ArrayList<>();
            out.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                String lower = name.toLowerCase(Locale.ROOT);
                JsonNode v = out.get(name);
                if (!lower.contains("confidence") || v == null || !v.isNumber()) continue;
                boolean hit = lowConfidenceFields.contains("*")
                        || lowConfidenceFields.stream().anyMatch(f -> lower.startsWith(f));
                if (hit) out.put(name, 0.35);
            }
        }
        out.put("mock", true);
        return out;
    }
}
