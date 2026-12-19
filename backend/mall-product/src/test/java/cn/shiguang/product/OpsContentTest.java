package cn.shiguang.product;

import static org.junit.jupiter.api.Assertions.*;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.ErrorCode;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 阶段十六：运营位配置（首页 Banner / 公告 / 热搜词）H2 MySQL 模式单测。
 * 覆盖：公开内容只返回启用项并按 sort 排序、Banner/公告/热搜词增删改与参数校验、热搜词唯一性、管理端含停用项。
 */
class OpsContentTest {
    private JdbcTemplate db;
    private OpsService service;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:ops_" + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa", "");
        db = new JdbcTemplate(ds);
        ddl();
        ObjectProvider<MeterRegistry> meters = new ObjectProvider<>() {
            @Override public MeterRegistry getObject() { return null; }
            @Override public MeterRegistry getObject(Object... args) { return null; }
        };
        CacheService cache = new CacheService(null, meters, false, 0.1, 10.0, 1800L, 10);
        service = new OpsService(db, cache);
    }

    private void ddl() {
        db.execute("""
            CREATE TABLE ops_banner(id BIGINT AUTO_INCREMENT PRIMARY KEY,
              created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              tag VARCHAR(40) NOT NULL, title VARCHAR(80) NOT NULL, subtitle VARCHAR(160) NOT NULL DEFAULT '',
              cta VARCHAR(40) NOT NULL, tone VARCHAR(16) NOT NULL DEFAULT 'b-green',
              link_url VARCHAR(200) NOT NULL DEFAULT '', is_tab TINYINT NOT NULL DEFAULT 0,
              sort INT NOT NULL DEFAULT 0, enabled TINYINT NOT NULL DEFAULT 1)
            """);
        db.execute("""
            CREATE TABLE ops_notice(id BIGINT AUTO_INCREMENT PRIMARY KEY,
              created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              content VARCHAR(200) NOT NULL, sort INT NOT NULL DEFAULT 0, enabled TINYINT NOT NULL DEFAULT 1)
            """);
        db.execute("""
            CREATE TABLE ops_hot_keyword(id BIGINT AUTO_INCREMENT PRIMARY KEY,
              created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
              keyword VARCHAR(40) NOT NULL, sort INT NOT NULL DEFAULT 0, enabled TINYINT NOT NULL DEFAULT 1)
            """);
    }

    private void seedBanner(String tag, String title, String tone, String link, int tab, int sort, int enabled) {
        db.update("""
            INSERT INTO ops_banner(tag,title,subtitle,cta,tone,link_url,is_tab,sort,enabled)
            VALUES(?,?,?,?,?,?,?,?,?)
            """, tag, title, title + "说明", "去看看", tone, link, tab, sort, enabled);
    }

    @Test
    void publicContentOnlyEnabledAndSorted() {
        seedBanner("新", "B-30", "b-ink", "/pages/search?keyword=旧书", 0, 30, 1);
        seedBanner("新", "B-10", "b-green", "/pages/category", 1, 10, 1);
        seedBanner("停", "B-0-停用", "b-clay", "/pages/recycle/create", 0, 0, 0);
        seedBanner("新", "B-20", "b-clay", "/pages/recycle/create", 0, 20, 1);
        db.update("INSERT INTO ops_notice(content,sort,enabled) VALUES('公告二',20,1),('公告一',10,1),('停用公告',0,0)");
        db.update("INSERT INTO ops_hot_keyword(keyword,sort,enabled) VALUES('旧书',10,1),('外套',20,1),('停用词',0,0)");

        OpsService.Content c = service.content();
        assertEquals(List.of("B-10", "B-20", "B-30"), c.banners().stream().map(OpsService.Banner::title).toList());
        assertTrue(c.banners().get(0).tab(), "is_tab=1 解析为 tab=true");
        assertEquals("/pages/category", c.banners().get(0).linkUrl());
        assertFalse(c.banners().get(1).tab());
        assertEquals("/pages/search?keyword=旧书", c.banners().get(2).linkUrl());
        assertEquals("b-ink", c.banners().get(2).tone());
        assertNotNull(c.banners().get(0).id());
        assertEquals(List.of("公告一", "公告二"), c.notices().stream().map(OpsService.Notice::content).toList());
        assertEquals(List.of("旧书", "外套"), c.hotKeywords());

        Map<String, Object> admin = service.adminContent();
        assertEquals(4, ((List<?>) admin.get("banners")).size(), "管理端包含停用 Banner");
        assertEquals(3, ((List<?>) admin.get("notices")).size());
        assertEquals(3, ((List<?>) admin.get("hotKeywords")).size());
        List<?> adminBanners = (List<?>) admin.get("banners");
        OpsService.AdminBanner first = (OpsService.AdminBanner) adminBanners.get(0);
        assertEquals("B-0-停用", first.title(), "管理端同样按 sort 升序");
        assertFalse(first.enabled());
        assertNotNull(first.createdAt());
    }

    @Test
    void bannerCrudAndValidation() {
        OpsService.AdminBanner created = service.createBanner(new OpsService.BannerReq(
                " 新客 ", " 新人礼 ", " 首单立减 ", " 去看看 ", "b-clay", "/pages/recycle/create", false, 5, null));
        assertEquals("新客", created.tag());
        assertEquals("新人礼", created.title());
        assertEquals("首单立减", created.subtitle());
        assertEquals("b-clay", created.tone());
        assertEquals("/pages/recycle/create", created.linkUrl());
        assertFalse(created.tab());
        assertEquals(5, created.sort());
        assertTrue(created.enabled());
        assertNotNull(created.id());

        OpsService.Content afterCreate = service.content();
        assertEquals(1, afterCreate.banners().size());
        assertEquals("新人礼", afterCreate.banners().get(0).title());

        long id = Long.parseLong(created.id());
        OpsService.AdminBanner updated = service.updateBanner(id, new OpsService.BannerReq(
                "新客", "新人礼2", "", "去看看", null, "/pages/category", true, 6, false));
        assertEquals("新人礼2", updated.title());
        assertEquals("", updated.subtitle());
        assertEquals("b-green", updated.tone(), "未指定配色时回退默认 b-green");
        assertTrue(updated.tab());
        assertEquals(6, updated.sort());
        assertFalse(updated.enabled());
        assertTrue(service.content().banners().isEmpty(), "停用后公开内容不再返回");

        // 参数校验：非法请求不得写库
        int before = db.queryForObject("SELECT COUNT(*) FROM ops_banner", Integer.class);
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq(" ", "T", "", "C", "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", " ", "", "C", "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", " ", "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-red", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "https://evil.example/x", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "/pages/../secret", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "/pages/a b", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "/pages/recycle/create", true, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "/pages/category?from=banner", true, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "", true, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "", false, -1, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "", false, 10000, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "x".repeat(81), "", "C", "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("x".repeat(41), "T", "", "C", "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "x".repeat(161), "C", "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "x".repeat(41), "b-green", "", false, 0, true)));
        assertInvalid(() -> service.createBanner(new OpsService.BannerReq("G", "T", "", "C", "b-green", "/pages/" + "x".repeat(195), false, 0, true)));
        assertInvalid(() -> service.createBanner(null));
        assertEquals(before, db.queryForObject("SELECT COUNT(*) FROM ops_banner", Integer.class), "非法请求不落库");

        assertMissing(() -> service.updateBanner(9999, new OpsService.BannerReq("G", "T", "", "C", "b-green", "", false, 0, true)));
        assertMissing(() -> service.deleteBanner(9999));

        assertEquals(true, service.deleteBanner(id).get("deleted"));
        assertTrue(service.adminBanners().isEmpty());
        assertMissing(() -> service.deleteBanner(id));
    }

    @Test
    void noticeAndKeywordCrudWithUniqueness() {
        OpsService.AdminNotice notice = service.createNotice(new OpsService.NoticeReq(" 系统公告 ", 2, null));
        assertEquals("系统公告", notice.content());
        assertTrue(notice.enabled());
        assertEquals(2, notice.sort());
        long noticeId = Long.parseLong(notice.id());
        assertEquals(1, service.content().notices().size());

        OpsService.AdminNotice off = service.createNotice(new OpsService.NoticeReq("停用公告", 1, false));
        assertEquals(1, service.content().notices().size(), "停用公告不进入公开内容");
        OpsService.AdminNotice updated = service.updateNotice(noticeId, new OpsService.NoticeReq("更新后的公告", 3, false));
        assertEquals("更新后的公告", updated.content());
        assertFalse(updated.enabled());
        assertTrue(service.content().notices().isEmpty());

        int noticesBefore = db.queryForObject("SELECT COUNT(*) FROM ops_notice", Integer.class);
        assertInvalid(() -> service.createNotice(new OpsService.NoticeReq(" ", 0, true)));
        assertInvalid(() -> service.createNotice(new OpsService.NoticeReq("x".repeat(201), 0, true)));
        assertInvalid(() -> service.createNotice(new OpsService.NoticeReq("内容", -1, true)));
        assertInvalid(() -> service.createNotice(null));
        assertInvalid(() -> service.updateNotice(noticeId, new OpsService.NoticeReq("", 0, true)));
        assertEquals(noticesBefore, db.queryForObject("SELECT COUNT(*) FROM ops_notice", Integer.class));
        assertMissing(() -> service.updateNotice(9999, new OpsService.NoticeReq("内容", 0, true)));
        assertMissing(() -> service.deleteNotice(9999));
        assertEquals(true, service.deleteNotice(Long.parseLong(off.id())).get("deleted"));
        assertEquals(1, ((List<?>) service.adminContent().get("notices")).size());

        // 热搜词
        OpsService.AdminKeyword k1 = service.createKeyword(new OpsService.KeywordReq(" 旧书 ", 10, null));
        assertEquals("旧书", k1.keyword());
        assertTrue(k1.enabled());
        OpsService.AdminKeyword k2 = service.createKeyword(new OpsService.KeywordReq("外套", 20, true));
        assertEquals(List.of("旧书", "外套"), service.content().hotKeywords());

        BusinessException dup = assertThrows(BusinessException.class,
                () -> service.createKeyword(new OpsService.KeywordReq(" 旧书 ", 30, true)));
        assertEquals(ErrorCode.CONFLICT, dup.code(), "重复热搜词返回 409");
        int kwBefore = db.queryForObject("SELECT COUNT(*) FROM ops_hot_keyword", Integer.class);
        assertEquals(2, kwBefore, "重复热搜词不落库");

        long k2Id = Long.parseLong(k2.id());
        BusinessException dupUpdate = assertThrows(BusinessException.class,
                () -> service.updateKeyword(k2Id, new OpsService.KeywordReq("旧书", 20, true)));
        assertEquals(ErrorCode.CONFLICT, dupUpdate.code());

        OpsService.AdminKeyword renamed = service.updateKeyword(k2Id, new OpsService.KeywordReq("外套", 5, true));
        assertEquals(5, renamed.sort(), "改回自身关键词不应误报重复");
        assertEquals(List.of("外套", "旧书"), service.content().hotKeywords(), "按 sort 重新排序");

        service.updateKeyword(k2Id, new OpsService.KeywordReq("外套", 5, false));
        assertEquals(List.of("旧书"), service.content().hotKeywords());

        assertInvalid(() -> service.createKeyword(new OpsService.KeywordReq(" ", 0, true)));
        assertInvalid(() -> service.createKeyword(new OpsService.KeywordReq("x".repeat(41), 0, true)));
        assertInvalid(() -> service.createKeyword(new OpsService.KeywordReq("新词", 10000, true)));
        assertInvalid(() -> service.createKeyword(null));
        assertMissing(() -> service.updateKeyword(9999, new OpsService.KeywordReq("新词", 0, true)));
        assertMissing(() -> service.deleteKeyword(9999));
        assertEquals(true, service.deleteKeyword(Long.parseLong(k1.id())).get("deleted"));
        assertTrue(service.content().hotKeywords().isEmpty());
    }

    private static void assertInvalid(org.junit.jupiter.api.function.Executable action) {
        BusinessException e = assertThrows(BusinessException.class, action);
        assertEquals(ErrorCode.INVALID, e.code(), "预期参数非法，实际为：" + e.getMessage());
    }

    private static void assertMissing(org.junit.jupiter.api.function.Executable action) {
        BusinessException e = assertThrows(BusinessException.class, action);
        assertEquals(ErrorCode.MISSING, e.code(), "预期记录不存在，实际为：" + e.getMessage());
    }
}
