package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 内容校验与宣传主张核实（阶段九）。
 * - 标题 ≤30 字、描述 150~250 字（硬约束，生成与人工修正后均校验）；
 * - 主张识别：赠品 / 奖项 / 版本 / 笔记签名附件（正则）、材质（属性字典规范值与同义词）；
 * - 核实口径：主张去除引导动词后的核心词必须出现在已核实信息（主数据结构化字段、已核实简介、版次备注）中，
 *   服装材质必须与单品材质一致；未核实主张进入审批拦截清单，不得通过审核也不得发布；
 * - 内容摘要：标题 + 描述 + 属性规范 JSON 的 sha256，用于审核结论与发布版本绑定。
 */
@Component
class ContentValidator {
    static final int TITLE_MAX = 30;
    static final int DESC_MIN = 150;
    static final int DESC_MAX = 250;

    private static final Pattern GIFT = Pattern.compile("(附赠|赠送|赠品|随书附送|加赠|附送|含书签|附书签|送书签|赠书签|含明信片|赠明信片)");
    private static final Pattern AWARD = Pattern.compile("([\\u4e00-\\u9fa5A-Za-z]{1,8}(?:文学奖|图书奖|奖章|奖项|大奖|金奖|银奖|铜奖|奖))");
    private static final Pattern EDITION = Pattern.compile("(初版|一版一印|一版二印|绝版|限量版|限量|典藏版|珍藏版|毛边本|修订版|增订版|第[一二三四五六七八九十0-9]{1,3}版)");
    private static final Pattern NOTE = Pattern.compile("(有笔记|含笔记|带笔记|附笔记|有划线|含划线|附划线|有批注|含批注|附批注|有签名|亲笔签名|作者签名|签名本|签名版|含附件|带附件|附光盘|含光盘)");
    private static final Pattern LEAD_VERB = Pattern.compile("^(曾获|荣获|获得|获评|评为|获|是|为|有|附|含|带|赠|送|随书附送|加赠)+");

    private final AttrDictionaryService dict;

    ContentValidator(AttrDictionaryService dict) { this.dict = dict; }

    void validateTitle(String title) {
        if (title == null || title.isBlank()) throw new BusinessException(ErrorCode.INVALID, "标题不能为空");
        if (title.trim().length() > TITLE_MAX) {
            throw new BusinessException(ErrorCode.INVALID, "标题超过 " + TITLE_MAX + " 字（当前 " + title.trim().length() + " 字）");
        }
    }

    void validateDesc(String desc) {
        if (desc == null || desc.isBlank()) throw new BusinessException(ErrorCode.INVALID, "描述不能为空");
        int len = desc.trim().length();
        if (len < DESC_MIN || len > DESC_MAX) {
            throw new BusinessException(ErrorCode.INVALID,
                    "描述字数需在 " + DESC_MIN + "~" + DESC_MAX + " 之间（当前 " + len + " 字）");
        }
    }

    /**
     * 识别内容中未核实的主张。
     *
     * @param productType BOOK / CLOTHING
     * @param materialValue 服装单品的正式材质（可为空；只有与正式材质一致才视为已核实）
     * @param verifiedText  已核实信息文本（主数据结构化字段、VERIFIED 简介、版次备注、单品结构化属性）
     * @return 未核实主张列表 [{type, text}]，为空表示全部通过
     */
    List<Map<String, String>> unverifiedClaims(String productType, String title, String desc,
                                               String materialValue, String verifiedText) {
        String text = (title == null ? "" : title) + "\n" + (desc == null ? "" : desc);
        String verified = verifiedText == null ? "" : verifiedText;
        List<Map<String, String>> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        scan(GIFT, "GIFT", text, verified, out, seen);
        scan(AWARD, "AWARD", text, verified, out, seen);
        scan(EDITION, "EDITION", text, verified, out, seen);
        scan(NOTE, "NOTE", text, verified, out, seen);
        if ("CLOTHING".equals(productType)) scanMaterial(text, materialValue, out, seen);
        return out;
    }

    private void scan(Pattern pattern, String type, String text, String verified,
                      List<Map<String, String>> out, Set<String> seen) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            String phrase = m.group(1);
            if (isVerified(phrase, verified)) continue;
            // 展示给审核员的文本取所在句（截断到 40 字以内），便于定位；去重按展示文本。
            String snippet = snippet(text, m.start(1), m.end(1));
            String dedupKey = type + ":" + snippet;
            if (seen.add(dedupKey)) out.add(claim(type, snippet));
        }
    }

    /** 取匹配所在句（以句号/分号/叹号/问号/换行分句），超过 40 字时以匹配词为中心截取窗口。 */
    private static String snippet(String text, int start, int end) {
        int left = start;
        while (left > 0 && "。；;！!？?\n".indexOf(text.charAt(left - 1)) < 0) left--;
        int right = end;
        while (right < text.length() && "。；;！!？?\n".indexOf(text.charAt(right)) < 0) right++;
        String clause = text.substring(left, right).trim();
        if (clause.length() <= 40) return clause.isEmpty() ? text.substring(start, end) : clause;
        int pad = Math.max(0, (40 - (end - start)) / 2);
        int s = Math.max(0, start - left - pad);
        int e = Math.min(clause.length(), s + 40);
        return clause.substring(s, e).trim();
    }

    private static String core(String phrase) {
        String c = phrase;
        for (int i = 0; i < 3; i++) {
            String next = LEAD_VERB.matcher(c).replaceFirst("");
            if (next.equals(c)) break;
            c = next;
        }
        // 句中带「曾获/荣获/获得/获评/评为/获」时取动词后的奖项核心词（如 本书曾获茅盾文学奖 → 茅盾文学奖）。
        String[] verbs = {"曾获", "荣获", "获得", "获评", "评为", "获"};
        int idx = -1;
        for (String v : verbs) {
            int i = c.lastIndexOf(v);
            if (i > idx) idx = i;
        }
        if (idx >= 0) {
            String tail = c.substring(idx + 1);
            if (tail.startsWith("得") || tail.startsWith("评")) tail = tail.substring(1);
            if (!tail.isBlank()) c = tail;
        }
        return c.isBlank() ? phrase : c;
    }

    /** 核实：去除引导动词后的核心词出现在已核实文本中（如「曾获茅盾文学奖」核心词「茅盾文学奖」）。 */
    static boolean isVerified(String phrase, String verifiedText) {
        if (verifiedText == null || verifiedText.isBlank()) return false;
        String core = core(phrase);
        if (core.length() >= 2 && verifiedText.contains(core)) return true;
        return verifiedText.contains(phrase);
    }

    private void scanMaterial(String text, String materialValue,
                              List<Map<String, String>> out, Set<String> seen) {
        String actualRaw = materialValue == null ? "" : materialValue.trim();
        String actual = actualRaw.isEmpty() ? null : normalizeMaterial(actualRaw);
        List<String> terms = materialTerms();
        for (String term : terms) {
            if (term.isEmpty() || !text.contains(term)) continue;
            String canon = normalizeMaterial(term);
            if (actual == null || !actual.equals(canon)) {
                if (seen.add("MATERIAL:" + canon)) out.add(claim("MATERIAL", term));
            }
        }
    }

    private String normalizeMaterial(String raw) {
        String n = dict.normalize("material", raw);
        return n == null ? raw.trim() : n;
    }

    /** 材质词表：字典规范值 + 同义词，按长度倒序便于优先匹配更长词。 */
    private List<String> materialTerms() {
        Set<String> terms = new LinkedHashSet<>();
        List<String> canon = dict.canonicalValues("material");
        if (canon != null) terms.addAll(canon);
        for (var row : dict.synonyms()) {
            if ("material".equals(String.valueOf(row.get("attr_key")))) {
                Object s = row.get("synonym");
                if (s != null) terms.add(String.valueOf(s));
            }
        }
        List<String> list = new ArrayList<>(terms);
        list.removeIf(t -> t == null || t.isBlank());
        list.sort((a, b) -> b.length() - a.length());
        return list;
    }

    private static Map<String, String> claim(String type, String text) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("text", text);
        return m;
    }

    /** 内容摘要：标题 + 描述 + 非空属性键值（排序）的规范化 JSON 的 sha256。 */
    String contentHash(String title, String desc, Map<String, Object> attrs) {
        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("title", title == null ? "" : title.trim());
        canonical.put("desc", desc == null ? "" : desc.trim());
        Map<String, Object> normalizedAttrs = new TreeMap<>();
        if (attrs != null) {
            for (var e : attrs.entrySet()) {
                if (e.getValue() == null) continue;
                String v = String.valueOf(e.getValue()).trim();
                if (!v.isEmpty()) normalizedAttrs.put(e.getKey(), v);
            }
        }
        canonical.put("attrs", normalizedAttrs);
        return sha256(Json.write(canonical));
    }

    static String sha256(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 不可用", e);
        }
    }

    /** 从快照 JSON 中提取字符串列表（claims 等）。 */
    static List<String> stringList(JsonNode arr) {
        List<String> out = new ArrayList<>();
        if (arr != null && arr.isArray()) for (JsonNode n : arr) if (n != null && !n.isNull()) out.add(n.asText());
        return out;
    }
}
