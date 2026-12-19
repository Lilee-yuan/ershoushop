package cn.shiguang.ai;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 管理端商品管理回归（H2 MySQL 模式，搭建最小表结构）：
 *  - 商品列表筛选与详情上架检查清单（回收草稿缺图/缺描述/缺服装品相材质瑕疵时被拦截）；
 *  - 图书草稿：改标题/描述生成待审版本 → 审核通过 → 上架，正式字段此时才更新、库存不重复入库；
 *  - 服装草稿：补齐属性/品相/材质/瑕疵后可上架；
 *  - 在售商品下架 → 重新上架 → 文案修订发布（修改库存不变）、仅改售价不发待审版本；
 *  - 图书库存盘点写盘点记录 + 库存流水，拒绝负库存/服装调整；
 *  - 分类增删改与保护（重名、大类不可删、有商品不可删）。
 */
class CatalogAdminAuditTest {
    private static final long OP = 900L;
    private JdbcTemplate db;
    private CatalogAdminService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
            "jdbc:h2:mem:catalog_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        ddl();
        AttrDictionaryService dict = new AttrDictionaryService(db);
        ContentValidator validator = new ContentValidator(dict);
        ContentFactsService facts = new ContentFactsService(db, dict);
        GoodsContentService content = new GoodsContentService(db, null, facts, null, null, validator, dict);
        ContentReviewService reviews = new ContentReviewService(db, null, validator, facts);
        ApplicationEventPublisher events = e -> {};
        PublishService publish = new PublishService(db, validator, facts, events, null);
        service = new CatalogAdminService(db, content, reviews, publish, events, null);
        seed();
    }

    private void ddl() {
        db.execute("""
            CREATE TABLE category(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, parent_id BIGINT, name VARCHAR(64) NOT NULL,
              category_code VARCHAR(64) NOT NULL, product_type VARCHAR(16))
            """);
        db.execute("""
            CREATE TABLE product(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, product_code VARCHAR(64) NOT NULL, product_type VARCHAR(16) NOT NULL,
              title VARCHAR(160) NOT NULL, sub_title VARCHAR(255), description VARCHAR(20000), category_id BIGINT NOT NULL,
              main_image VARCHAR(512), sale_price DECIMAL(10,2) NOT NULL DEFAULT 0, market_price DECIMAL(10,2),
              stock_mode VARCHAR(12) NOT NULL DEFAULT 'QTY', status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
              source VARCHAR(12) NOT NULL DEFAULT 'RECYCLE', published_at TIMESTAMP, deleted BOOLEAN NOT NULL DEFAULT FALSE,
              content_version INT NOT NULL DEFAULT 0, pending_title VARCHAR(160), pending_desc VARCHAR(20000),
              pending_attrs VARCHAR(20000), pending_hash VARCHAR(64), approved_content_version INT, approved_hash VARCHAR(64),
              published_content_version INT, inbound_status VARCHAR(16) NOT NULL DEFAULT 'PENDING', inbound_confirmed_at TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE book_product(product_id BIGINT, product_type VARCHAR(16), isbn VARCHAR(13), edition_note VARCHAR(255))
            """);
        db.execute("""
            CREATE TABLE book_isbn_master(isbn VARCHAR(13) PRIMARY KEY, title VARCHAR(200), author VARCHAR(160),
              publisher VARCHAR(120), publish_month VARCHAR(7), edition VARCHAR(48), intro VARCHAR(20000),
              data_status VARCHAR(20), category_id BIGINT)
            """);
        db.execute("""
            CREATE TABLE book_sku(sku_id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, isbn VARCHAR(13),
              grade VARCHAR(16), sale_price DECIMAL(10,2), stock_qty INT DEFAULT 0, locked_qty INT DEFAULT 0)
            """);
        db.execute("""
            CREATE TABLE clothing_item(id BIGINT AUTO_INCREMENT PRIMARY KEY, product_id BIGINT, product_type VARCHAR(16),
              item_code VARCHAR(64), kind VARCHAR(64), brand VARCHAR(80), color VARCHAR(32), material VARCHAR(128),
              size VARCHAR(32), grade VARCHAR(16), images VARCHAR(20000), flaw_desc VARCHAR(500), status VARCHAR(16),
              locked_order_item_id BIGINT)
            """);
        db.execute("""
            CREATE TABLE ai_review_task(id BIGINT AUTO_INCREMENT PRIMARY KEY, task_id BIGINT, review_type VARCHAR(16),
              product_id BIGINT, content_version INT, ai_snapshot VARCHAR(30000), result VARCHAR(16),
              corrected_data VARCHAR(20000), final_snapshot VARCHAR(30000), final_hash VARCHAR(64), reviewer_id BIGINT,
              decided_at TIMESTAMP, duration_ms BIGINT, invalidated BOOLEAN DEFAULT FALSE,
              created_at TIMESTAMP, updated_at TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE category_attr_dict(id BIGINT AUTO_INCREMENT PRIMARY KEY, attr_key VARCHAR(64),
              canonical_value VARCHAR(128), enabled BOOLEAN DEFAULT TRUE, sort_no INT DEFAULT 0, category_scope VARCHAR(32))
            """);
        db.execute("""
            CREATE TABLE attr_synonym(id BIGINT AUTO_INCREMENT PRIMARY KEY, attr_key VARCHAR(64), synonym VARCHAR(64),
              canonical_value VARCHAR(128))
            """);
        db.execute("""
            CREATE TABLE stock_adjust_log(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP,
              product_id BIGINT, sku_id BIGINT, delta INT, before_qty INT, after_qty INT, reason VARCHAR(200), operator_id BIGINT)
            """);
        db.execute("""
            CREATE TABLE inventory_event(id BIGINT AUTO_INCREMENT PRIMARY KEY, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
              product_id BIGINT, sku_id BIGINT, source_type VARCHAR(32), source_line_id BIGINT, action VARCHAR(32),
              available_delta INT, locked_delta INT, UNIQUE(source_type,source_line_id,action))
            """);
        db.execute("""
            CREATE TABLE recycle_order(id BIGINT PRIMARY KEY, order_no VARCHAR(64), member_id BIGINT, channel VARCHAR(12),
              status VARCHAR(32), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
            """);
        db.execute("""
            CREATE TABLE recycle_item(id BIGINT PRIMARY KEY, recycle_order_id BIGINT, item_type VARCHAR(16),
              actual_grade VARCHAR(16), deal_price DECIMAL(10,2), flaw_desc VARCHAR(500), clothing_desc VARCHAR(20000),
              product_id BIGINT)
            """);
    }

    private static String bookDesc() {
        // 14 字 × 15 = 210 字，落在 150～250 字要求内，且不含赠品/奖项/版本/笔记/材质等主张词。
        return "品相良好干净整洁适合日常阅读".repeat(15);
    }

    private static String clothingDesc() {
        // 12 字 × 18 = 216 字，同样不含主张词。
        return "成色良好已消毒可直接穿着".repeat(18);
    }

    private void seed() {
        db.update("INSERT INTO category(id,parent_id,name,category_code,product_type) VALUES(1,NULL,'图书','demo-books','BOOK')");
        db.update("INSERT INTO category(id,parent_id,name,category_code,product_type) VALUES(2,NULL,'服装','demo-clothes','CLOTHING')");
        db.update("INSERT INTO category(id,parent_id,name,category_code,product_type) VALUES(3,1,'小说','demo-fiction','BOOK')");
        db.update("INSERT INTO category(id,parent_id,name,category_code,product_type) VALUES(4,1,'历史','demo-history','BOOK')");
        db.update("INSERT INTO category(id,parent_id,name,category_code,product_type) VALUES(5,2,'上衣','demo-tops','CLOTHING')");
        db.update("INSERT INTO category(id,parent_id,name,category_code,product_type) VALUES(6,2,'外套','demo-coats','CLOTHING')");
        db.execute("ALTER TABLE category ALTER COLUMN id RESTART WITH 100");

        db.update("""
            INSERT INTO book_isbn_master(isbn,title,author,publisher,publish_month,edition,intro,data_status,category_id)
            VALUES('9787000000018','雨后街巷','示例作者','示例出版社','2020-01','1','一本旧书。','VERIFIED',3)
            """);
        db.update("""
            INSERT INTO book_isbn_master(isbn,title,author,publisher,publish_month,edition,intro,data_status,category_id)
            VALUES('9787000000010','山谷来信','示例作者','示例出版社','2021-05','1','一本旧书。','VERIFIED',3)
            """);

        String desc = bookDesc();
        db.update("""
            INSERT INTO product(id,product_code,product_type,title,description,category_id,main_image,sale_price,
              stock_mode,status,source,content_version,inbound_status,deleted)
            VALUES(10,'RTEST1','BOOK','回收图书 9787000000018','',3,NULL,9.00,'QTY','DRAFT','RECYCLE',0,'CONFIRMED',FALSE)
            """);
        db.update("""
            INSERT INTO product(id,product_code,product_type,title,description,category_id,main_image,sale_price,
              stock_mode,status,source,content_version,inbound_status,deleted)
            VALUES(11,'RTEST2','CLOTHING','回收服装 外套','',6,NULL,30.00,'UNIQUE','DRAFT','RECYCLE',0,'CONFIRMED',FALSE)
            """);
        db.update("""
            INSERT INTO product(id,product_code,product_type,title,description,category_id,main_image,sale_price,
              stock_mode,status,source,content_version,published_content_version,published_at,inbound_status,deleted)
            VALUES(12,'RTEST3','BOOK','山谷来信',?,3,'/api/file/a.jpg',12.00,'QTY','ON_SALE','MANUAL',1,1,CURRENT_TIMESTAMP,'CONFIRMED',FALSE)
            """, desc);
        db.execute("ALTER TABLE product ALTER COLUMN id RESTART WITH 100");

        db.update("INSERT INTO book_product(product_id,product_type,isbn) VALUES(10,'BOOK','9787000000018')");
        db.update("INSERT INTO book_product(product_id,product_type,isbn) VALUES(12,'BOOK','9787000000010')");
        db.update("""
            INSERT INTO book_sku(sku_id,product_id,isbn,grade,sale_price,stock_qty,locked_qty)
            VALUES(1,10,'9787000000018','LIKE_NEW',9.00,1,0)
            """);
        db.update("""
            INSERT INTO book_sku(sku_id,product_id,isbn,grade,sale_price,stock_qty,locked_qty)
            VALUES(2,12,'9787000000010','GOOD',12.00,2,0)
            """);
        db.execute("ALTER TABLE book_sku ALTER COLUMN sku_id RESTART WITH 100");

        db.update("""
            INSERT INTO clothing_item(id,product_id,product_type,item_code,kind,brand,status)
            VALUES(1,11,'CLOTHING','RC-1','外套','示例','IN_STOCK')
            """);
        db.execute("ALTER TABLE clothing_item ALTER COLUMN id RESTART WITH 100");

        db.update("INSERT INTO recycle_order(id,order_no,member_id,channel,status) VALUES(1,'R202612170001',1,'HOME','SETTLED')");
        db.update("""
            INSERT INTO recycle_item(id,recycle_order_id,item_type,actual_grade,deal_price,flaw_desc,product_id)
            VALUES(1,1,'BOOK','LIKE_NEW',6.00,'封面轻微折痕',10)
            """);
    }

    @Test
    void listAndDetailExposeIssues() {
        Map<String, Object> listed = service.list("DRAFT", "BOOK", null, "9787000000018", 1, 20);
        assertEquals(1L, ((Number) listed.get("total")).longValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) listed.get("items");
        assertEquals(10L, ((Number) items.get(0).get("id")).longValue());
        assertEquals("DRAFT", items.get(0).get("status"));
        assertEquals("小说", items.get(0).get("categoryName"));
        assertEquals(0, new BigDecimal("9.00").compareTo(new BigDecimal(String.valueOf(items.get(0).get("displayPrice")))));
        assertEquals(1, ((Number) items.get(0).get("stockQty")).intValue());
        assertEquals(0L, ((Number) items.get(0).get("pendingReviewCount")).longValue());

        BusinessException badStatus = assertThrows(BusinessException.class,
            () -> service.list("SOLD", null, null, null, 1, 20));
        assertEquals(ErrorCode.INVALID, badStatus.code());

        Map<String, Object> detail = service.detail(10);
        assertEquals(Boolean.FALSE, detail.get("canPublish"));
        List<?> issues = (List<?>) detail.get("issues");
        assertTrue(issues.contains("请上传商品主图"));
        assertTrue(issues.contains("请填写商品描述（150～250 字）"));
        Map<?, ?> recycle = (Map<?, ?>) detail.get("recycle");
        assertEquals("R202612170001", recycle.get("orderNo"));
        assertEquals("9787000000018", ((Map<?, ?>) detail.get("book")).get("isbn"));

        Map<String, Object> clothingDetail = service.detail(11);
        List<?> clothingIssues = (List<?>) clothingDetail.get("issues");
        assertTrue(clothingIssues.contains("请选择服装品相"));
        assertTrue(clothingIssues.contains("请填写服装材质（发布前需核实材质）"));
        assertTrue(clothingIssues.contains("请填写瑕疵披露（无瑕疵请填“无明显瑕疵”）"));
        assertTrue(clothingIssues.contains("请上传商品主图"));
    }

    @Test
    void pendingInboundDraftIsFlaggedInIssues() {
        db.update("UPDATE product SET inbound_status='PENDING' WHERE id=11");
        Map<String, Object> detail = service.detail(11);
        List<?> issues = (List<?>) detail.get("issues");
        assertTrue(issues.stream().anyMatch(x -> String.valueOf(x).contains("入库确认")),
            "AI 草稿未入库确认时检查清单应明确提示，避免上架时才被后端拦截");
    }

    @Test
    void editBookDraftApproveAndPublish() {
        String desc = bookDesc();
        Map<String, Object> updated = service.update(10, new CatalogAdminService.UpdateReq(
            "雨后街巷 九成新", "文学小说", desc, 4L, "/api/file/book.jpg",
            null, new BigDecimal("15.00"),
            List.of(new CatalogAdminService.SkuPrice(1L, new BigDecimal("12.00"))),
            null, null, null, null, null, null, null), OP);
        Map<?, ?> content = (Map<?, ?>) updated.get("content");
        assertEquals(Boolean.TRUE, content.get("hasPending"));
        assertEquals(Boolean.FALSE, content.get("pendingApproved"));
        assertEquals(1, ((Number) content.get("version")).intValue());
        assertNotNull(content.get("latestReviewId"));
        assertEquals("雨后街巷 九成新", content.get("pendingTitle"));
        // 待审内容不覆盖正式字段：发布前标题仍是旧标题
        assertEquals("回收图书 9787000000018", updated.get("title"));
        assertEquals(4L, ((Number) updated.get("categoryId")).longValue());
        assertEquals("/api/file/book.jpg", updated.get("mainImage"));
        assertEquals(0, new BigDecimal("12.00").compareTo(new BigDecimal(String.valueOf(updated.get("salePrice")))));
        Map<?, ?> sku = (Map<?, ?>) ((List<?>) ((Map<?, ?>) updated.get("book")).get("skus")).get(0);
        assertEquals(0, new BigDecimal("12.00").compareTo(new BigDecimal(String.valueOf(sku.get("salePrice")))));
        assertEquals(Boolean.FALSE, updated.get("canPublish"));

        // 未审核通过不能上架（检查清单拦截）
        BusinessException blocked = assertThrows(BusinessException.class, () -> service.publishNow(10, OP));
        assertEquals(ErrorCode.INVALID, blocked.code());

        Map<String, Object> approved = service.approve(10, OP);
        assertEquals(Boolean.FALSE, approved.get("alreadyApproved"));
        Map<?, ?> ad = (Map<?, ?>) approved.get("detail");
        assertEquals(Boolean.TRUE, ((Map<?, ?>) ad.get("content")).get("pendingApproved"));
        assertEquals(Boolean.TRUE, ad.get("canPublish"));
        assertTrue(((List<?>) ad.get("issues")).isEmpty());
        // 重复审核通过幂等
        assertEquals(Boolean.TRUE, service.approve(10, OP).get("alreadyApproved"));

        Map<String, Object> published = service.publishNow(10, OP);
        assertEquals("PUBLISHED", published.get("action"));
        Map<?, ?> pd = (Map<?, ?>) published.get("detail");
        assertEquals("ON_SALE", pd.get("status"));
        assertEquals("雨后街巷 九成新", pd.get("title"));
        assertEquals(desc, pd.get("description"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) pd.get("content")).get("hasPending"));
        assertEquals(1, ((Number) ((Map<?, ?>) pd.get("content")).get("publishedVersion")).intValue());
        // 发布不重复入库，库存仍为 1
        assertEquals(1, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=1", Integer.class));
        assertEquals(0, new BigDecimal("12.00").compareTo(
            db.queryForObject("SELECT sale_price FROM book_sku WHERE sku_id=1", BigDecimal.class)));
    }

    @Test
    void clothingDraftNeedsAttrsThenPublishes() {
        String desc = clothingDesc();
        Map<String, Object> partial = service.update(11, new CatalogAdminService.UpdateReq(
            "藏青灯芯绒外套", "秋季外套", desc, 6L, "/api/file/coat.jpg",
            new BigDecimal("59.00"), new BigDecimal("99.00"), null,
            "外套", "示例品牌", "藏青", null, "L", null, null), OP);
        List<?> partialIssues = (List<?>) partial.get("issues");
        assertTrue(partialIssues.contains("请选择服装品相"));
        assertTrue(partialIssues.contains("请填写服装材质（发布前需核实材质）"));
        assertTrue(partialIssues.contains("请填写瑕疵披露（无瑕疵请填“无明显瑕疵”）"));
        assertEquals(Boolean.FALSE, partial.get("canPublish"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) partial.get("content")).get("hasPending"));

        // 补齐品相/材质/瑕疵（标题描述未变化，不新增待审版本）
        Map<String, Object> full = service.update(11, new CatalogAdminService.UpdateReq(
            "藏青灯芯绒外套", "秋季外套", desc, 6L, "/api/file/coat.jpg",
            new BigDecimal("59.00"), new BigDecimal("99.00"), null,
            "外套", "示例品牌", "藏青", "棉", "L", "GOOD", "袖口轻微起球"), OP);
        assertEquals(1, ((Number) ((Map<?, ?>) full.get("content")).get("version")).intValue());
        assertEquals(List.of("请先点击「审核通过」完成内容审核后再上架"), full.get("issues"));

        service.approve(11, OP);
        Map<String, Object> published = service.publishNow(11, OP);
        assertEquals("PUBLISHED", published.get("action"));
        Map<?, ?> detail = (Map<?, ?>) published.get("detail");
        assertEquals("ON_SALE", detail.get("status"));
        Map<?, ?> clothing = (Map<?, ?>) detail.get("clothing");
        assertEquals("GOOD", clothing.get("grade"));
        assertEquals("棉", clothing.get("material"));
        assertEquals("袖口轻微起球", clothing.get("flawDesc"));
        assertEquals("IN_STOCK", clothing.get("status"));
        assertEquals("藏青灯芯绒外套", detail.get("title"));
    }

    @Test
    void offShelfRelistAndContentRevisionDoNotTouchStock() {
        Map<String, Object> off = service.takeOffShelf(12, OP);
        assertEquals("OFF_SHELF", off.get("status"));
        BusinessException again = assertThrows(BusinessException.class, () -> service.takeOffShelf(12, OP));
        assertEquals(ErrorCode.CONFLICT, again.code());

        Map<String, Object> relisted = service.publishNow(12, OP);
        assertEquals("RESHELVED", relisted.get("action"));
        assertEquals("ON_SALE", ((Map<?, ?>) relisted.get("detail")).get("status"));
        assertEquals(2, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=2", Integer.class));

        // 在售商品改标题/描述：生成待审 v2，审核通过后再发布修订
        String desc = bookDesc();
        Map<String, Object> edited = service.update(12, new CatalogAdminService.UpdateReq(
            "山谷来信 新阅", "旧书新读", desc, 3L, "/api/file/a.jpg",
            null, null, List.of(new CatalogAdminService.SkuPrice(2L, new BigDecimal("12.00"))),
            null, null, null, null, null, null, null), OP);
        assertEquals("山谷来信", edited.get("title"));
        Map<?, ?> content = (Map<?, ?>) edited.get("content");
        assertEquals(2, ((Number) content.get("version")).intValue());
        assertEquals(Boolean.TRUE, content.get("hasPending"));
        assertEquals(Boolean.FALSE, edited.get("canPublishRevision"));

        BusinessException notYet = assertThrows(BusinessException.class, () -> service.publishNow(12, OP));
        assertEquals(ErrorCode.CONFLICT, notYet.code());

        service.approve(12, OP);
        Map<String, Object> revised = service.publishNow(12, OP);
        assertEquals("CONTENT_REVISED", revised.get("action"));
        Map<?, ?> rd = (Map<?, ?>) revised.get("detail");
        assertEquals("山谷来信 新阅", rd.get("title"));
        assertEquals(desc, rd.get("description"));
        assertEquals(2, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=2", Integer.class));

        // 只改售价/划线价（标题描述不变）：即时生效，不生成待审版本，也无需发布
        Map<String, Object> priceOnly = service.update(12, new CatalogAdminService.UpdateReq(
            "山谷来信 新阅", "旧书新读", desc, 3L, "/api/file/a.jpg",
            null, new BigDecimal("19.00"), List.of(new CatalogAdminService.SkuPrice(2L, new BigDecimal("15.00"))),
            null, null, null, null, null, null, null), OP);
        assertEquals(Boolean.FALSE, ((Map<?, ?>) priceOnly.get("content")).get("hasPending"));
        assertEquals(2, ((Number) ((Map<?, ?>) priceOnly.get("content")).get("version")).intValue());
        assertEquals(Boolean.FALSE, priceOnly.get("canPublishRevision"));
        BusinessException nothing = assertThrows(BusinessException.class, () -> service.publishNow(12, OP));
        assertEquals(ErrorCode.CONFLICT, nothing.code());
        assertEquals(0, new BigDecimal("15.00").compareTo(
            db.queryForObject("SELECT sale_price FROM book_sku WHERE sku_id=2", BigDecimal.class)));
    }

    @Test
    void stockAdjustWritesAuditLogAndRejectsInvalid() {
        Map<String, Object> detail = service.adjustStock(10,
            new CatalogAdminService.StockAdjustReq(1L, 2, "盘点补录"), OP);
        Map<?, ?> sku = (Map<?, ?>) ((List<?>) ((Map<?, ?>) detail.get("book")).get("skus")).get(0);
        assertEquals(3, ((Number) sku.get("stockQty")).intValue());

        Map<String, Object> log = db.queryForMap("SELECT delta,before_qty,after_qty,reason,operator_id FROM stock_adjust_log");
        assertEquals(2, ((Number) log.get("delta")).intValue());
        assertEquals(1, ((Number) log.get("before_qty")).intValue());
        assertEquals(3, ((Number) log.get("after_qty")).intValue());
        assertEquals("盘点补录", log.get("reason"));
        assertEquals(OP, ((Number) log.get("operator_id")).longValue());
        Map<String, Object> event = db.queryForMap("SELECT action,available_delta FROM inventory_event WHERE source_type='ADMIN_ADJUST'");
        assertEquals("ADJUST", event.get("action"));
        assertEquals(2, ((Number) event.get("available_delta")).intValue());

        BusinessException negative = assertThrows(BusinessException.class,
            () -> service.adjustStock(10, new CatalogAdminService.StockAdjustReq(1L, -5, "报损"), OP));
        assertEquals(ErrorCode.INVALID, negative.code());
        assertThrows(BusinessException.class, () -> service.adjustStock(10, new CatalogAdminService.StockAdjustReq(1L, 0, "无效"), OP));
        assertThrows(BusinessException.class, () -> service.adjustStock(10, new CatalogAdminService.StockAdjustReq(1L, 1, "  "), OP));
        assertThrows(BusinessException.class, () -> service.adjustStock(10, new CatalogAdminService.StockAdjustReq(2L, 1, "非本商品 SKU"), OP));
        BusinessException clothing = assertThrows(BusinessException.class,
            () -> service.adjustStock(11, new CatalogAdminService.StockAdjustReq(1L, 1, "服装不支持"), OP));
        assertEquals(ErrorCode.INVALID, clothing.code());
        assertEquals(3, db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=1", Integer.class));
    }

    @Test
    void categoryMaintenanceGuards() {
        List<Map<String, Object>> tree = service.categories();
        assertEquals(2, tree.size());
        Map<String, Object> books = tree.stream().filter(r -> "BOOK".equals(r.get("type"))).findFirst().orElseThrow();
        List<?> kids = (List<?>) books.get("children");
        assertEquals(2, kids.size());
        Map<?, ?> fiction = kids.stream().map(k -> (Map<?, ?>) k)
            .filter(k -> "小说".equals(k.get("name"))).findFirst().orElseThrow();
        assertEquals(2L, ((Number) fiction.get("productCount")).longValue());

        BusinessException dup = assertThrows(BusinessException.class,
            () -> service.createCategory(new CatalogAdminService.CategoryReq(1L, "小说")));
        assertEquals(ErrorCode.CONFLICT, dup.code());
        assertThrows(BusinessException.class, () -> service.createCategory(new CatalogAdminService.CategoryReq(1L, " ")));
        assertThrows(BusinessException.class, () -> service.createCategory(new CatalogAdminService.CategoryReq(3L, "三级")));

        List<Map<String, Object>> after = service.createCategory(new CatalogAdminService.CategoryReq(1L, "科幻"));
        Map<?, ?> created = null;
        for (Map<String, Object> root : after) {
            if (!"BOOK".equals(root.get("type"))) continue;
            for (Object c : (List<?>) root.get("children")) {
                Map<?, ?> child = (Map<?, ?>) c;
                if ("科幻".equals(child.get("name"))) created = child;
            }
        }
        assertNotNull(created);
        long newId = ((Number) created.get("id")).longValue();
        assertTrue(newId >= 100);
        assertEquals("BOOK", created.get("type"));

        BusinessException renameDup = assertThrows(BusinessException.class,
            () -> service.renameCategory(newId, new CatalogAdminService.CategoryReq(null, "小说")));
        assertEquals(ErrorCode.CONFLICT, renameDup.code());
        assertThrows(BusinessException.class, () -> service.renameCategory(1L, new CatalogAdminService.CategoryReq(null, "改根")));
        List<Map<String, Object>> renamed = service.renameCategory(newId, new CatalogAdminService.CategoryReq(null, "科幻小说"));
        assertTrue(renamed.stream().anyMatch(r -> ((List<?>) r.get("children")).stream()
            .anyMatch(c -> "科幻小说".equals(((Map<?, ?>) c).get("name")))));

        BusinessException rootDel = assertThrows(BusinessException.class, () -> service.deleteCategory(1L));
        assertEquals(ErrorCode.CONFLICT, rootDel.code());
        BusinessException usedDel = assertThrows(BusinessException.class, () -> service.deleteCategory(3L));
        assertEquals(ErrorCode.CONFLICT, usedDel.code());
        List<Map<String, Object>> deleted = service.deleteCategory(newId);
        assertTrue(deleted.stream().allMatch(r -> ((List<?>) r.get("children")).stream()
            .noneMatch(c -> ((Number) ((Map<?, ?>) c).get("id")).longValue() == newId)));
        // 空分类（历史）可删除
        service.deleteCategory(4L);
    }
}
