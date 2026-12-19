package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 内容生成/发布校验共用的事实数据构建：
 * 图书取主数据（book_isbn_master）+ 版次备注 + SKU 品相；服装取单品结构化属性 + 瑕疵披露。
 * verifiedText 只包含结构化已核实信息（主数据 VERIFIED 的简介才计入），用于宣传主张核实。
 */
@Component
class ContentFactsService {
    private static final Map<String, String> GRADE_LABELS = Map.of(
            "NEW", "全新", "LIKE_NEW", "九成新", "GOOD", "八成新", "ACCEPTABLE", "七成新");
    private static final List<String> CLOTHING_ATTRS = List.of("kind", "brand", "color", "material", "size");

    private final JdbcTemplate db;
    private final AttrDictionaryService dict;

    ContentFactsService(JdbcTemplate db, AttrDictionaryService dict) {
        this.db = db;
        this.dict = dict;
    }

    static String gradeLabel(String grade) {
        return grade == null ? null : GRADE_LABELS.get(grade);
    }

    /** 构建事实数据。商品不存在或已删除抛 10004。 */
    Map<String, Object> build(long productId) {
        var rows = db.queryForList("""
            SELECT id,product_code,product_type,title,sub_title,description,sale_price,category_id,main_image,status,source
            FROM product WHERE id=? AND deleted=FALSE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        String type = String.valueOf(p.get("product_type"));
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("productId", String.valueOf(productId));
        facts.put("productType", type);
        facts.put("productCode", p.get("product_code"));
        facts.put("title", p.get("title"));
        facts.put("subTitle", p.get("sub_title"));
        facts.put("salePrice", p.get("sale_price") == null ? null : String.valueOf(p.get("sale_price")));
        facts.put("status", p.get("status"));
        facts.put("mainImage", p.get("main_image"));
        facts.put("verifiedClaims", List.of());
        if ("BOOK".equals(type)) buildBook(productId, facts);
        else buildClothing(productId, facts);
        return facts;
    }

    private void buildBook(long productId, Map<String, Object> facts) {
        String isbn = null;
        String editionNote = null;
        var bp = db.queryForList("SELECT isbn,edition_note FROM book_product WHERE product_id=?", productId);
        if (!bp.isEmpty()) {
            isbn = bp.get(0).get("isbn") == null ? null : String.valueOf(bp.get(0).get("isbn"));
            editionNote = bp.get(0).get("edition_note") == null ? null : String.valueOf(bp.get(0).get("edition_note"));
        }
        facts.put("isbn", isbn);
        facts.put("editionNote", editionNote);
        String bookTitle = facts.get("title") == null ? null : String.valueOf(facts.get("title"));
        String author = null, publisher = null, publishMonth = null, edition = null, masterStatus = null;
        String intro = null;
        if (isbn != null) {
            var m = db.queryForList("""
                SELECT title,author,publisher,publish_month,edition,intro,data_status
                FROM book_isbn_master WHERE isbn=?
                """, isbn);
            if (!m.isEmpty()) {
                var mm = m.get(0);
                bookTitle = str(mm.get("title"));
                author = str(mm.get("author"));
                publisher = str(mm.get("publisher"));
                publishMonth = str(mm.get("publish_month"));
                edition = str(mm.get("edition"));
                intro = str(mm.get("intro"));
                masterStatus = str(mm.get("data_status"));
            }
        }
        String grade = null;
        var skus = db.queryForList("""
            SELECT sku_id,grade,sale_price,stock_qty FROM book_sku
            WHERE product_id=?
            ORDER BY CASE grade WHEN 'NEW' THEN 1 WHEN 'LIKE_NEW' THEN 2 WHEN 'GOOD' THEN 3
                                WHEN 'ACCEPTABLE' THEN 4 ELSE 5 END, sku_id
            """, productId);
        List<Map<String, Object>> skuList = new ArrayList<>();
        for (var s : skus) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("skuId", String.valueOf(s.get("sku_id")));
            m.put("grade", s.get("grade"));
            m.put("gradeLabel", gradeLabel(str(s.get("grade"))));
            m.put("salePrice", s.get("sale_price") == null ? null : String.valueOf(s.get("sale_price")));
            m.put("stockQty", s.get("stock_qty"));
            skuList.add(m);
            if (grade == null) grade = str(s.get("grade"));
        }
        facts.put("isbn", isbn);
        facts.put("bookTitle", bookTitle);
        facts.put("author", author);
        facts.put("publisher", publisher);
        facts.put("publishMonth", publishMonth);
        facts.put("edition", edition);
        facts.put("masterStatus", masterStatus);
        facts.put("grade", grade);
        facts.put("gradeLabel", gradeLabel(grade));
        facts.put("skus", skuList);
        facts.put("flawDesc", null); // 图书瑕疵由人工在生成/审核时补充，默认如实写待补充

        // 已核实信息：主数据结构化字段 + 版次备注；简介仅在主数据已核实（VERIFIED）时计入。
        List<String> verified = new ArrayList<>();
        for (String v : Arrays.asList(bookTitle, author, publisher, publishMonth, edition, editionNote)) {
            if (v != null && !v.isBlank()) verified.add(v);
        }
        if ("VERIFIED".equals(masterStatus) && intro != null && !intro.isBlank()) verified.add(intro);
        facts.put("verifiedText", String.join("；", verified));
    }

    private void buildClothing(long productId, Map<String, Object> facts) {
        var rows = db.queryForList("""
            SELECT item_code,kind,brand,color,material,size,grade,images,flaw_desc,status
            FROM clothing_item WHERE product_id=? LIMIT 1
            """, productId);
        String kind = null, brand = null, color = null, material = null, size = null, grade = null, flaw = null;
        if (!rows.isEmpty()) {
            var c = rows.get(0);
            kind = str(c.get("kind"));
            brand = str(c.get("brand"));
            color = str(c.get("color"));
            material = str(c.get("material"));
            size = str(c.get("size"));
            grade = str(c.get("grade"));
            flaw = str(c.get("flaw_desc"));
            facts.put("itemCode", c.get("item_code"));
            facts.put("clothingStatus", c.get("status"));
        }
        facts.put("kind", kind);
        facts.put("brand", brand);
        facts.put("color", color);
        facts.put("material", material);
        facts.put("size", size);
        facts.put("grade", grade);
        facts.put("gradeLabel", gradeLabel(grade));
        facts.put("flawDesc", flaw);

        List<String> missing = new ArrayList<>();
        Map<String, Object> candidates = new LinkedHashMap<>();
        Map<String, List<String>> all = dict.all();
        for (String attr : CLOTHING_ATTRS) {
            String cur = switch (attr) {
                case "kind" -> kind; case "brand" -> brand; case "color" -> color;
                case "material" -> material; default -> size;
            };
            if (cur == null || cur.isBlank()) {
                missing.add(attr);
                List<String> vals = all.get(attr);
                if (vals != null && !vals.isEmpty()) candidates.put(attr, vals.get(0));
            }
        }
        facts.put("missingAttrs", missing);
        facts.put("candidates", candidates);

        List<String> verified = new ArrayList<>();
        for (String v : Arrays.asList(kind, brand, color, material, size, flaw)) {
            if (v != null && !v.isBlank()) verified.add(v);
        }
        facts.put("verifiedText", String.join("；", verified));
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    /** 从已生成的事实中解析子字段（避免重复查库）。 */
    static String txt(JsonNode facts, String key) {
        if (facts == null) return null;
        JsonNode n = facts.get(key);
        if (n == null || n.isNull()) return null;
        String s = n.asText().trim();
        return s.isEmpty() ? null : s;
    }

    static BigDecimal decimal(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal b) return b;
        try { return new BigDecimal(String.valueOf(o)); } catch (NumberFormatException e) { return null; }
    }
}
