package cn.shiguang.ai;

import java.util.*;
import java.util.regex.*;

/** ISBN 工具：校验位验证、ISBN-10/13 互转、从 OCR 文本块中提取候选。 */
final class IsbnUtils {
    private static final Pattern ISBN13 = Pattern.compile("(97[89][\\d\\- ]{10,17}\\d)");
    private static final Pattern ISBN10 = Pattern.compile("(?<![\\d])([\\d][\\d\\- ]{8,13}[\\dXx])(?![\\dXx])");

    private IsbnUtils() {}

    /** 去除连字符与空白并转大写。 */
    static String compact(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[\\-\\s]", "").toUpperCase(Locale.ROOT);
    }

    static boolean validIsbn13(String isbn) {
        if (isbn == null || !isbn.matches("97[89]\\d{10}")) return false;
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (isbn.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        return (10 - sum % 10) % 10 == isbn.charAt(12) - '0';
    }

    static boolean validIsbn10(String isbn) {
        if (isbn == null || !isbn.matches("\\d{9}[\\dX]")) return false;
        int sum = 0;
        for (int i = 0; i < 9; i++) sum += (isbn.charAt(i) - '0') * (10 - i);
        int last = isbn.charAt(9) == 'X' ? 10 : isbn.charAt(9) - '0';
        return (sum + last) % 11 == 0;
    }

    /** ISBN-10 → ISBN-13（978 前缀 + 重算校验位）；非法返回 null。 */
    static String isbn10To13(String isbn10) {
        String s = compact(isbn10);
        if (!validIsbn10(s)) return null;
        String d12 = "978" + s.substring(0, 9);
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (d12.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        return d12 + ((10 - sum % 10) % 10);
    }

    /** 规范为合法 ISBN-13；输入可以是 ISBN-10 或 ISBN-13，非法返回 null。 */
    static String toIsbn13(String raw) {
        String s = compact(raw);
        if (validIsbn13(s)) return s;
        return isbn10To13(s);
    }

    /**
     * 从文本块提取 ISBN 候选（按 13 位优先、10 位其次），仅返回校验位合法的 ISBN-13（去重保序）。
     * 文本中的 ISBN-10 会转换为 ISBN-13。
     */
    static List<String> extractFromTexts(List<String> texts) {
        if (texts == null || texts.isEmpty()) return List.of();
        String joined = String.join("\n", texts.stream().filter(Objects::nonNull).toList());
        LinkedHashSet<String> out = new LinkedHashSet<>();
        Matcher m13 = ISBN13.matcher(joined);
        while (m13.find()) {
            String c = toIsbn13(m13.group(1));
            if (c != null) out.add(c);
        }
        Matcher m10 = ISBN10.matcher(joined);
        while (m10.find()) {
            String c = toIsbn13(m10.group(1));
            if (c != null) out.add(c);
        }
        return new ArrayList<>(out);
    }

    /** 从条码字符串列表提取合法 ISBN-13（条码可能带 ISBN 前缀或 EAN 校验位）。 */
    static List<String> extractFromBarcodes(List<String> barcodes) {
        if (barcodes == null) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String b : barcodes) {
            if (b == null) continue;
            String s = b.replaceAll("[^0-9Xx]", "");
            String c = toIsbn13(s);
            if (c != null) out.add(c);
        }
        return new ArrayList<>(out);
    }

    /** 两个 ISBN 是否仅相差 1 位（近似匹配，OCR 误识别场景）。 */
    static boolean nearMatch(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) if (a.charAt(i) != b.charAt(i)) diff++;
        return diff == 1;
    }
}
