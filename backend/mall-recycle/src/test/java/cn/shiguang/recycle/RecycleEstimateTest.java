package cn.shiguang.recycle;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 在线估价单测（H2 MySQL 模式）：验证估价预览与下单同口径，返回可解释明细（基础价/品相系数/行情系数/联动）。
 */
class RecycleEstimateTest {
    private JdbcTemplate db;
    private RecycleService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
            "jdbc:h2:mem:recycleestimate_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE book_isbn_master(isbn VARCHAR(13) PRIMARY KEY, title VARCHAR(200), author VARCHAR(160), publisher VARCHAR(160), category_id BIGINT)");
        db.execute("CREATE TABLE book_sku(sku_id BIGINT, isbn VARCHAR(13), grade VARCHAR(16), sale_price DECIMAL(10,2), stock_qty INT)");
        db.execute("CREATE TABLE category(id BIGINT PRIMARY KEY, name VARCHAR(64), parent_id BIGINT)");
        db.execute("CREATE TABLE recycle_price_rule(id BIGINT AUTO_INCREMENT PRIMARY KEY, category_id BIGINT, version INT, base_price DECIMAL(10,2), grade_factors TEXT, market_factor DECIMAL(10,4))");
        db.execute("CREATE TABLE price_factor_snapshot(business_date DATE, product_type VARCHAR(16), isbn VARCHAR(13), category_id BIGINT, stock_qty INT, sales_30d INT)");

        db.update("INSERT INTO category VALUES(2,'服装',NULL),(3,'小说',1),(5,'上衣',2),(6,'外套',2)");
        db.update("INSERT INTO recycle_price_rule(category_id,version,base_price,grade_factors,market_factor) VALUES(2,1,10.00,'{}',1.0000),(6,1,30.00,'{}',1.2000)");

        // 在架售价 18 元（≥15 触发上浮 10%），库存 2（<3 不触发滞销下调）。
        db.update("INSERT INTO book_isbn_master VALUES('9787000000018','雨后街巷','示例作者','示例出版社',3)");
        db.update("INSERT INTO book_sku VALUES(1,'9787000000018','LIKE_NEW',18.00,2)");

        ExternalBookDataService books = isbn -> "9787000000018".equals(isbn)
            ? Optional.of(new ExternalBookDataService.BookData(isbn, "雨后街巷", "示例作者", "示例出版社"))
            : Optional.empty();
        ExternalRecycleSystemService recycle = new ExternalRecycleSystemService() {
            @Override public String submitOrder(String orderNo, String channel) { return "LEGACY-" + orderNo; }
            @Override public String queryStatus(String externalOrderNo) { return "SUBMITTED"; }
        };
        service = new RecycleService(db, books, recycle, new PricingRuleEngine(), new SalePricingLinkService(db, 4, 3));
    }

    @Test
    void bookQuoteReturnsBreakdownAndAppliesBoost() {
        Map<String, Object> q = service.quoteBook("9787000000018", "GOOD");
        assertEquals("雨后街巷", q.get("title"));
        assertEquals("示例作者", q.get("author"));
        assertEquals(true, q.get("known"));
        assertEquals(true, q.get("matched"));
        assertMoney("20.00", q.get("basePrice"));
        assertMoney("0.30", q.get("gradeFactor"));
        assertMoney("1.0000", q.get("marketFactor"));
        assertMoney("0.10", q.get("bookBoost"));
        assertMoney("0.00", q.get("bookDiscount"));
        // 20 × 0.30 × 1.00 × (1 + 0.10 - 0) = 6.60
        assertMoney("6.60", q.get("estimatePrice"));
        assertEquals("品相良好", q.get("gradeLabel"));
    }

    @Test
    void bookQuoteFallsBackToLocalMasterAndLinkFactor() {
        // 外部书库未命中，但本地主数据有书目；上个已完成周期热销 → 联动系数 1.05。
        db.update("INSERT INTO book_isbn_master VALUES('9787000000099','本地书目','本地作者','本地社',3)");
        db.update("INSERT INTO book_sku VALUES(2,'9787000000099','LIKE_NEW',18.00,2)");
        db.update("INSERT INTO price_factor_snapshot VALUES(DATE '2020-01-01','BOOK','9787000000099',NULL,0,5)");

        Map<String, Object> q = service.quoteBook("9787000000099", "GOOD");
        assertMoney("6.93", q.get("estimatePrice")); // 20 × 0.30 × 1.05
        assertEquals(true, q.get("known"));
        assertEquals("本地书目", q.get("title"));
        assertEquals(true, q.get("linkApplied"));
        assertMoney("1.05", q.get("linkFactor"));
        assertTrue(String.valueOf(q.get("linkReason")).contains("×1.05"));
        assertEquals(5, ((Number) q.get("linkSales30")).intValue());
    }

    @Test
    void clothingQuoteUsesCategoryRuleAndFallsBackToRootRule() {
        db.update("INSERT INTO price_factor_snapshot VALUES(DATE '2020-01-01','CLOTHING',NULL,6,10,0)");

        Map<String, Object> coat = service.quoteClothing("外套", "GOOD");
        assertEquals(6L, ((Number) coat.get("categoryId")).longValue());
        assertMoney("30.00", coat.get("basePrice"));
        assertMoney("1.2000", coat.get("marketFactor"));
        assertMoney("0.85", coat.get("linkFactor")); // 商品自身：库存 10 ≥4 且近30天销量 0 <3 → 积压 ×0.85
        // 30 × 0.30 × 1.20 × 0.85 = 9.18
        assertMoney("9.18", coat.get("estimatePrice"));

        Map<String, Object> shirt = service.quoteClothing("上衣", "LIKE_NEW");
        // 上衣无独立规则 → 回退服装根分类 base 10 / market 1.0；无快照 → link 1.0
        assertEquals(5L, ((Number) shirt.get("categoryId")).longValue());
        assertMoney("10.00", shirt.get("basePrice"));
        assertMoney("1.0000", shirt.get("marketFactor"));
        assertMoney("4.50", shirt.get("estimatePrice")); // 10 × 0.45
    }

    @Test
    void estimateReturnsPerItemErrorsAndTotalOfValidItems() {
        List<RecycleService.ItemReq> items = List.of(
            new RecycleService.ItemReq("BOOK", "9787000000018", null, null, null, null, null, goodCondition()),
            new RecycleService.ItemReq("BOOK", "", null, null, null, null, null, goodCondition()),
            new RecycleService.ItemReq("BOOK", "12345", null, null, null, null, null, goodCondition()),
            new RecycleService.ItemReq("CLOTHING", null, "LIKE_NEW", "上衣", "示例品牌", "描述", null,
                goodClothingCondition())
        );
        Map<String, Object> res = service.estimate(items);
        assertEquals(4, ((Number) res.get("itemCount")).intValue());
        assertEquals(2, ((Number) res.get("validCount")).intValue());
        assertEquals(1, ((Number) res.get("bookCount")).intValue());
        assertEquals(1, ((Number) res.get("clothingCount")).intValue());
        assertMoney("9.60", res.get("estimateTotal")); // 图书 6.60 + 服装 10 × 0.30 = 3.00

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("items");
        assertEquals(Boolean.FALSE, rows.get(1).get("valid"));
        assertTrue(String.valueOf(rows.get(1).get("error")).contains("ISBN"));
        assertEquals(Boolean.FALSE, rows.get(2).get("valid"));
        assertTrue(String.valueOf(rows.get(2).get("error")).contains("10 位"));
        assertEquals(3, ((Number) rows.get(3).get("index")).intValue());
    }

    @Test
    void estimateDerivesBookGradeFromChecklistAndRejectsIncompleteOrNonRecyclable() {
        // 4 项未答全：不能只凭口头自评，返回提示
        Map<String, Object> missing = service.estimate(List.of(
            new RecycleService.ItemReq("BOOK", "9787000000018", null, null, null, null, null,
                Map.of("cover", "AS_NEW"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> missingRow = ((List<Map<String, Object>>) missing.get("items")).get(0);
        assertEquals(Boolean.FALSE, missingRow.get("valid"));
        assertTrue(String.valueOf(missingRow.get("error")).contains("品相自查"));

        // 缺页：命中不回收项，不进入预估
        Map<String, Object> rejected = service.estimate(List.of(
            new RecycleService.ItemReq("BOOK", "9787000000018", null, null, null, null, null,
                Map.of("cover", "AS_NEW", "spine", "INTACT", "inner", "MISSING", "authenticity", "GENUINE"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> rejectedRow = ((List<Map<String, Object>>) rejected.get("items")).get(0);
        assertEquals(Boolean.FALSE, rejectedRow.get("valid"));
        assertTrue(String.valueOf(rejectedRow.get("error")).contains("暂不回收"));

        // 各项接近全新 → 100 分 → 几乎全新（0.45）；20 × 0.45 × 1.10 = 9.90
        Map<String, Object> likeNew = service.estimate(List.of(
            new RecycleService.ItemReq("BOOK", "9787000000018", null, null, null, null, null,
                Map.of("cover", "AS_NEW", "spine", "INTACT", "inner", "CLEAN", "authenticity", "GENUINE"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) likeNew.get("items")).get(0);
        assertEquals(Boolean.TRUE, row.get("valid"));
        assertEquals(100, ((Number) row.get("conditionScore")).intValue());
        assertEquals("LIKE_NEW", row.get("grade"));
        assertMoney("9.90", row.get("estimatePrice"));
        assertEquals(4, ((List<?>) row.get("conditionSelections")).size());
        assertMoney("9.90", likeNew.get("estimateTotal"));
    }

    @Test
    void estimateDerivesClothingGradeFromChecklistAndRejectsIncompleteOrNonRecyclable() {
        // 未完成清单：服装也不能只凭口头自评等级
        @SuppressWarnings("unchecked")
        Map<String, Object> missingRow = ((List<Map<String, Object>>) service.estimate(List.of(
            new RecycleService.ItemReq("CLOTHING", null, null, "上衣", null, null, null,
                Map.of("fabric", "PRISTINE")))).get("items")).get(0);
        assertEquals(Boolean.FALSE, missingRow.get("valid"));
        assertTrue(String.valueOf(missingRow.get("error")).contains("服装品相自查"));

        // 破洞：命中不回收项，不进入预估
        @SuppressWarnings("unchecked")
        Map<String, Object> rejectedRow = ((List<Map<String, Object>>) service.estimate(List.of(
            new RecycleService.ItemReq("CLOTHING", null, null, "上衣", null, null, null,
                Map.of("fabric", "TORN", "shape", "INTACT", "label", "COMPLETE", "authenticity", "GENUINE"))))
            .get("items")).get(0);
        assertEquals(Boolean.FALSE, rejectedRow.get("valid"));
        assertTrue(String.valueOf(rejectedRow.get("error")).contains("暂不回收"));

        // 各项接近全新 → 100 分 → 几乎全新（0.45）：10 × 0.45 = 4.50
        Map<String, Object> likeNew = service.estimate(List.of(
            new RecycleService.ItemReq("CLOTHING", null, null, "上衣", null, null, null,
                Map.of("fabric", "PRISTINE", "shape", "INTACT", "label", "COMPLETE", "authenticity", "GENUINE"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> row = ((List<Map<String, Object>>) likeNew.get("items")).get(0);
        assertEquals(Boolean.TRUE, row.get("valid"));
        assertEquals(100, ((Number) row.get("conditionScore")).intValue());
        assertEquals("LIKE_NEW", row.get("grade"));
        assertMoney("4.50", row.get("estimatePrice"));
        assertEquals(4, ((List<?>) row.get("conditionSelections")).size());
        assertMoney("4.50", likeNew.get("estimateTotal"));
    }

    /** 82 分 → 品相良好（0.30）：封面轻微磨损 5 + 书脊轻微压痕 5 + 内页少量划线 8。 */
    private static Map<String, String> goodCondition() {
        return Map.of("cover", "LIGHT_WEAR", "spine", "FADED",
            "inner", "LIGHT_MARKS", "authenticity", "GENUINE");
    }

    /** 76 分 → 品相良好（0.30）：面料轻微起球 8 + 版型轻微褶皱 5 + 缺备用扣 6 + 轻微存放气味 5。 */
    private static Map<String, String> goodClothingCondition() {
        return Map.of("fabric", "SLIGHT_PILLING", "shape", "MINOR",
            "label", "PARTIAL", "authenticity", "STORAGE_ODOR");
    }

    private static void assertMoney(String expected, Object actual) {
        assertNotNull(actual, "金额字段不应为空");
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(actual))),
            "期望 " + expected + "，实际 " + actual);
    }
}
