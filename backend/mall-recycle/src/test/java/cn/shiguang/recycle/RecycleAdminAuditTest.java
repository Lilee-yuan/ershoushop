package cn.shiguang.recycle;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 管理端回收质检审核工作台回归（H2 MySQL 模式）：
 * 列表按状态分组并汇总件数/预估/成交金额；详情返回明细；质检落库瑕疵说明并校验成交价；完成质检前必须全部明细已质检。
 */
class RecycleAdminAuditTest {
    private JdbcTemplate db;
    private RecycleAdminService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:recycleaudit_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("""
            CREATE TABLE recycle_order(id BIGINT PRIMARY KEY, order_no VARCHAR(64), member_id BIGINT,
              channel VARCHAR(12), status VARCHAR(32), quote_version INT DEFAULT 0, created_at TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE recycle_item(id BIGINT PRIMARY KEY, recycle_order_id BIGINT, item_type VARCHAR(16),
              isbn VARCHAR(13), title VARCHAR(200), author VARCHAR(160), category_name VARCHAR(64), brand VARCHAR(80),
              clothing_desc TEXT, images TEXT, self_grade VARCHAR(16), actual_grade VARCHAR(16), grade VARCHAR(16),
              self_condition VARCHAR(600), self_condition_score INT, qc_condition VARCHAR(600), qc_condition_score INT,
              estimate_price DECIMAL(10,2), deal_price DECIMAL(10,2), inspection_result VARCHAR(16),
              flaw_desc VARCHAR(500), product_id BIGINT, sku_id BIGINT, priced_at TIMESTAMP)
            """);
        service = new RecycleAdminService(db, new BalanceService(db));
    }

    private void order(long id, String status) {
        db.update("INSERT INTO recycle_order(id,order_no,member_id,channel,status,created_at) VALUES(?,?,?,?,?,CURRENT_TIMESTAMP)",
            id, "R" + id, 1L, "HOME", status);
    }

    private void item(long id, long orderId, String type, double estimate, Double deal, String result) {
        db.update("""
            INSERT INTO recycle_item(id,recycle_order_id,item_type,isbn,title,category_name,self_grade,estimate_price,deal_price,inspection_result)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """, id, orderId, type, "BOOK".equals(type) ? "9787000000018" : null,
            "BOOK".equals(type) ? "雨后街巷" : null, "BOOK".equals(type) ? null : "外套",
            "GOOD", estimate, deal, result);
    }

    @Test
    void listGroupsOrdersWithTotalsAndDetailExposesItems() {
        order(10, "SUBMITTED");
        order(11, "USER_CONFIRMED");
        order(12, "USER_REJECTED");
        item(100, 10, "BOOK", 6.00, null, null);
        item(101, 10, "CLOTHING", 20.00, null, null);
        item(102, 11, "BOOK", 6.60, 9.00, "PASS");
        item(103, 11, "BOOK", 5.00, 0.00, "FAIL");
        item(104, 12, "BOOK", 6.00, null, null);

        List<Map<String, Object>> pending = service.listOrders("PENDING_QC");
        assertEquals(1, pending.size(), "待质检分组只应包含 SUBMITTED/COLLECTED/QUALITY_CHECKING");
        Map<String, Object> o10 = pending.get(0);
        assertEquals("10", String.valueOf(o10.get("id")));
        assertEquals(2L, ((Number) o10.get("itemCount")).longValue());
        assertEquals(0, new BigDecimal("26.00").compareTo(new BigDecimal(String.valueOf(o10.get("estimateTotal")))));

        List<Map<String, Object>> confirmed = service.listOrders("USER_CONFIRMED");
        assertEquals(1, confirmed.size());
        Map<String, Object> o11 = confirmed.get(0);
        assertEquals(2L, ((Number) o11.get("itemCount")).longValue());
        // 成交合计只计 PASS 明细，FAIL 的 0 元不参与
        assertEquals(0, new BigDecimal("9.00").compareTo(new BigDecimal(String.valueOf(o11.get("dealTotal")))));

        Map<String, Object> detail = service.orderDetail(10);
        assertEquals("SUBMITTED", detail.get("status"));
        List<?> items = (List<?>) detail.get("items");
        assertEquals(2, items.size());
        Map<?, ?> first = (Map<?, ?>) items.get(0);
        assertEquals("BOOK", first.get("itemType"));
        assertEquals("雨后街巷", first.get("title"));

        // 不存在的回收单
        BusinessException e = assertThrows(BusinessException.class, () -> service.orderDetail(999));
        assertEquals(ErrorCode.MISSING, e.code());
    }

    @Test
    void inspectPersistsFlawAndValidatesBeforeComplete() {
        order(20, "SUBMITTED");
        item(200, 20, "BOOK", 6.00, null, null);
        item(201, 20, "CLOTHING", 20.00, null, null);

        // PASS 必须有成交价
        BusinessException noPrice = assertThrows(BusinessException.class, () -> service.inspect(20, 200,
            new RecycleAdminService.InspectReq("LIKE_NEW", null, "PASS", "封面轻微折痕")));
        assertEquals(ErrorCode.INVALID, noPrice.code());
        // 负数成交价拒绝
        BusinessException negative = assertThrows(BusinessException.class, () -> service.inspect(20, 200,
            new RecycleAdminService.InspectReq("LIKE_NEW", new BigDecimal("-1"), "PASS", null)));
        assertEquals(ErrorCode.INVALID, negative.code());
        // 非法质检结论拒绝
        BusinessException badResult = assertThrows(BusinessException.class, () -> service.inspect(20, 200,
            new RecycleAdminService.InspectReq("LIKE_NEW", new BigDecimal("9"), "OK", null)));
        assertEquals(ErrorCode.INVALID, badResult.code());

        // 第一件通过：进入 QUALITY_CHECKING，瑕疵说明落库
        service.inspect(20, 200, new RecycleAdminService.InspectReq("LIKE_NEW", new BigDecimal("10.00"), "PASS", "  封面轻微折痕  "));
        assertEquals("QUALITY_CHECKING", db.queryForObject("SELECT status FROM recycle_order WHERE id=20", String.class));
        assertEquals("LIKE_NEW", db.queryForObject("SELECT actual_grade FROM recycle_item WHERE id=200", String.class));
        assertEquals("LIKE_NEW", db.queryForObject("SELECT grade FROM recycle_item WHERE id=200", String.class));
        assertEquals("PASS", db.queryForObject("SELECT inspection_result FROM recycle_item WHERE id=200", String.class));
        assertEquals("封面轻微折痕", db.queryForObject("SELECT flaw_desc FROM recycle_item WHERE id=200", String.class), "首尾空白应被裁剪");
        BigDecimal savedDeal = db.queryForObject("SELECT deal_price FROM recycle_item WHERE id=200", BigDecimal.class);
        assertEquals(0, new BigDecimal("10.00").compareTo(savedDeal));

        // 还有明细未质检时不允许完成
        BusinessException incomplete = assertThrows(BusinessException.class, () -> service.completeInspection(20));
        assertEquals(ErrorCode.CONFLICT, incomplete.code());

        // 第二件不通过：可为空成交价，且瑕疵说明可留空
        service.inspect(20, 201, new RecycleAdminService.InspectReq("ACCEPTABLE", null, "FAIL", ""));
        assertEquals("FAIL", db.queryForObject("SELECT inspection_result FROM recycle_item WHERE id=201", String.class));
        assertNull(db.queryForObject("SELECT flaw_desc FROM recycle_item WHERE id=201", String.class));
        assertNull(db.queryForObject("SELECT deal_price FROM recycle_item WHERE id=201", BigDecimal.class));

        // 全部已质检后可完成 → PRICED；重复完成应冲突
        service.completeInspection(20);
        assertEquals("PRICED", db.queryForObject("SELECT status FROM recycle_order WHERE id=20", String.class));
        BusinessException again = assertThrows(BusinessException.class, () -> service.completeInspection(20));
        assertEquals(ErrorCode.CONFLICT, again.code());

        // 已进入 PRICED 后不允许再改质检结果
        BusinessException locked = assertThrows(BusinessException.class, () -> service.inspect(20, 200,
            new RecycleAdminService.InspectReq("GOOD", new BigDecimal("5.00"), "PASS", null)));
        assertEquals(ErrorCode.CONFLICT, locked.code());
    }

    @Test
    void inspectBookWithConditionDerivesGradeAndPrice() {
        order(40, "SUBMITTED");
        item(400, 40, "BOOK", 6.00, null, null);
        RecycleService quoteStub = new RecycleService(db, null, null, null, null) {
            @Override
            Map<String, Object> quoteBook(String isbn, String selfGrade, BookConditionRubric.Result condition) {
                assertEquals("GOOD", selfGrade);
                assertEquals(82, condition.score());
                return Map.of("estimatePrice", new BigDecimal("6.60"));
            }
        };
        RecycleAdminService svc = new RecycleAdminService(db, new BalanceService(db), quoteStub);
        Map<String, String> good = Map.of("cover", "LIGHT_WEAR", "spine", "FADED",
            "inner", "LIGHT_MARKS", "authenticity", "GENUINE");

        // 即使前端传入人工成交价，系统也按同一份清单重算品相与成交价。
        Map<String, Object> saved = svc.inspect(40, 400, new RecycleAdminService.InspectReq(
            null, new BigDecimal("999.00"), "PASS", "封面轻微磨损", good));
        assertEquals("GOOD", saved.get("actualGrade"));
        assertEquals("PASS", saved.get("inspectionResult"));
        assertEquals(0, new BigDecimal("6.60").compareTo((BigDecimal) saved.get("dealPrice")));
        assertEquals("GOOD", db.queryForObject("SELECT actual_grade FROM recycle_item WHERE id=400", String.class));
        assertEquals(0, new BigDecimal("6.60").compareTo(
            db.queryForObject("SELECT deal_price FROM recycle_item WHERE id=400", BigDecimal.class)));
        assertEquals(82, ((Number) db.queryForObject(
            "SELECT qc_condition_score FROM recycle_item WHERE id=400", Integer.class)).intValue());
        assertNotNull(db.queryForObject("SELECT qc_condition FROM recycle_item WHERE id=400", String.class));

        // 命中不回收项（缺页）：自动判 FAIL、成交价留空。
        order(41, "SUBMITTED");
        item(401, 41, "BOOK", 6.00, null, null);
        Map<String, String> missing = Map.of("cover", "AS_NEW", "spine", "INTACT",
            "inner", "MISSING", "authenticity", "GENUINE");
        Map<String, Object> failed = svc.inspect(41, 401, new RecycleAdminService.InspectReq(
            null, new BigDecimal("9.00"), "PASS", null, missing));
        assertEquals("FAIL", failed.get("inspectionResult"));
        assertNull(failed.get("dealPrice"));
        assertEquals("FAIL", db.queryForObject("SELECT inspection_result FROM recycle_item WHERE id=401", String.class));
        assertNull(db.queryForObject("SELECT deal_price FROM recycle_item WHERE id=401", BigDecimal.class));
    }

    @Test
    void inspectClothingWithConditionDerivesGradeAndPrice() {
        order(50, "SUBMITTED");
        item(500, 50, "CLOTHING", 20.00, null, null);
        RecycleService quoteStub = new RecycleService(db, null, null, null, null) {
            @Override
            Map<String, Object> quoteClothing(String categoryName, String selfGrade,
                                              ClothingConditionRubric.Result condition) {
                assertEquals("外套", categoryName);
                assertEquals("GOOD", selfGrade);
                assertEquals(76, condition.score());
                return Map.of("estimatePrice", new BigDecimal("9.18"));
            }
        };
        RecycleAdminService svc = new RecycleAdminService(db, new BalanceService(db), quoteStub);
        Map<String, String> good = Map.of("fabric", "SLIGHT_PILLING", "shape", "MINOR",
            "label", "PARTIAL", "authenticity", "STORAGE_ODOR");

        // 即使前端传入人工品相与成交价，系统也按同一份清单重算品相与成交价。
        Map<String, Object> saved = svc.inspect(50, 500, new RecycleAdminService.InspectReq(
            "NEW", new BigDecimal("999.00"), "PASS", "领口轻微起球", good));
        assertEquals("GOOD", saved.get("actualGrade"));
        assertEquals("PASS", saved.get("inspectionResult"));
        assertEquals(0, new BigDecimal("9.18").compareTo((BigDecimal) saved.get("dealPrice")));
        assertEquals("GOOD", db.queryForObject("SELECT actual_grade FROM recycle_item WHERE id=500", String.class));
        assertEquals(0, new BigDecimal("9.18").compareTo(
            db.queryForObject("SELECT deal_price FROM recycle_item WHERE id=500", BigDecimal.class)));
        assertEquals(76, ((Number) db.queryForObject(
            "SELECT qc_condition_score FROM recycle_item WHERE id=500", Integer.class)).intValue());
        assertNotNull(db.queryForObject("SELECT qc_condition FROM recycle_item WHERE id=500", String.class));

        // 命中不回收项（破洞）：自动判 FAIL、成交价留空。
        order(51, "SUBMITTED");
        item(501, 51, "CLOTHING", 20.00, null, null);
        Map<String, String> torn = Map.of("fabric", "TORN", "shape", "INTACT",
            "label", "COMPLETE", "authenticity", "GENUINE");
        Map<String, Object> failed = svc.inspect(51, 501, new RecycleAdminService.InspectReq(
            null, new BigDecimal("5.00"), "PASS", null, torn));
        assertEquals("FAIL", failed.get("inspectionResult"));
        assertNull(failed.get("dealPrice"));
        assertEquals("FAIL", db.queryForObject("SELECT inspection_result FROM recycle_item WHERE id=501", String.class));
        assertNull(db.queryForObject("SELECT deal_price FROM recycle_item WHERE id=501", BigDecimal.class));
    }

    @Test
    void inspectRejectsForeignItemId() {
        order(30, "SUBMITTED");
        item(300, 30, "BOOK", 6.00, null, null);
        BusinessException e = assertThrows(BusinessException.class, () -> service.inspect(30, 999,
            new RecycleAdminService.InspectReq("GOOD", new BigDecimal("6.00"), "PASS", null)));
        assertEquals(ErrorCode.MISSING, e.code());
        assertEquals("SUBMITTED", db.queryForObject("SELECT status FROM recycle_order WHERE id=30", String.class));
    }
}
