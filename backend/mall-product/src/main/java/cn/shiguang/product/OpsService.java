package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阶段十六 · 小程序运营位配置（首页 Banner / 公告 / 热搜词）。
 *  - 小程序公开接口只读取「启用」项，按 sort 升序；
 *  - 管理端可增删改、启停、排序，修改后递增 ops 缓存版本使公开内容立即失效；
 *  - 缓存仅存纯展示字段（无时间字段），避免 JDBC 时间类型差异影响缓存序列化。
 * 另提供「拾光回声」近 7 天回收统计：只读聚合、匿名可访问，供首页信任条展示。
 */
@Service
class OpsService {
    private static final Logger log = LoggerFactory.getLogger(OpsService.class);
    private static final List<String> TONES = List.of("b-green", "b-clay", "b-ink");
    private static final List<String> TAB_PAGES = List.of("/pages/index", "/pages/category", "/pages/mine");
    private static final int MAX_SORT = 9999;

    private final JdbcTemplate db;
    private final CacheService cache;

    OpsService(JdbcTemplate db, CacheService cache) {
        this.db = db;
        this.cache = cache;
    }

    // ---------- 公开内容 ----------

    record Banner(String id, String tag, String title, String subtitle, String cta, String tone, String linkUrl, boolean tab) {}

    record Notice(String id, String content) {}

    record Content(List<Banner> banners, List<Notice> notices, List<String> hotKeywords) {}

    /** 小程序读取的运营内容：只含启用项，按 sort、id 升序。 */
    Content content() {
        String key = cache.enabled() ? "ops:v" + cache.version("ops") : "ops";
        Content c = cache.orLoad(key, Content.class, Duration.ofMinutes(3), this::loadContent);
        if (c == null) return new Content(List.of(), List.of(), List.of());
        return new Content(nvl(c.banners()), nvl(c.notices()), nvl(c.hotKeywords()));
    }

    private Content loadContent() {
        List<Banner> banners = db.query("""
                SELECT id,tag,title,subtitle,cta,tone,link_url,is_tab FROM ops_banner
                WHERE enabled=1 ORDER BY sort ASC, id ASC
                """, (rs, i) -> new Banner(
                String.valueOf(rs.getLong("id")), rs.getString("tag"), rs.getString("title"),
                rs.getString("subtitle"), rs.getString("cta"), rs.getString("tone"),
                rs.getString("link_url"), rs.getInt("is_tab") != 0));
        List<Notice> notices = db.query("""
                SELECT id,content FROM ops_notice WHERE enabled=1 ORDER BY sort ASC, id ASC
                """, (rs, i) -> new Notice(String.valueOf(rs.getLong("id")), rs.getString("content")));
        List<String> keywords = db.queryForList("""
                SELECT keyword FROM ops_hot_keyword WHERE enabled=1 ORDER BY sort ASC, id ASC
                """, String.class);
        return new Content(banners, notices, keywords);
    }

    private static <T> List<T> nvl(List<T> v) { return v == null ? List.of() : v; }

    // ---------- 拾光回声 ----------

    record Echo(long recycleCount, BigDecimal bookAvg, BigDecimal clothingAvg) {}

    /**
     * 近 7 天回收统计（拾光回声）：
     *  - 件数按回收单创建时间关联明细计数（recycle_item 关联 recycle_order.created_at）；
     *  - 均价取已定价（deal_price 非空）记录，无数据时为 null，由前端展示兜底文案；
     *  - 聚合查询无 GROUP BY 恒返回一行，空表安全；COALESCE 兜底件数为 0。
     */
    Echo echo() {
        LocalDateTime since = LocalDateTime.now().minusDays(7);
        return db.queryForObject("""
                SELECT COALESCE(COUNT(*),0) AS recycle_count,
                       ROUND(AVG(CASE WHEN ri.item_type='BOOK' AND ri.deal_price IS NOT NULL THEN ri.deal_price END),2) AS book_avg,
                       ROUND(AVG(CASE WHEN ri.item_type='CLOTHING' AND ri.deal_price IS NOT NULL THEN ri.deal_price END),2) AS clothing_avg
                FROM recycle_item ri
                JOIN recycle_order ro ON ro.id=ri.recycle_order_id
                WHERE ro.created_at>=?
                """, (rs, i) -> new Echo(rs.getLong("recycle_count"),
                rs.getBigDecimal("book_avg"), rs.getBigDecimal("clothing_avg")), since);
    }

    // ---------- 管理端视图 ----------

    record AdminBanner(String id, String tag, String title, String subtitle, String cta, String tone,
                       String linkUrl, boolean tab, int sort, boolean enabled,
                       Object createdAt, Object updatedAt) {}

    record AdminNotice(String id, String content, int sort, boolean enabled, Object createdAt, Object updatedAt) {}

    record AdminKeyword(String id, String keyword, int sort, boolean enabled, Object createdAt, Object updatedAt) {}

    Map<String, Object> adminContent() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("banners", adminBanners());
        out.put("notices", adminNotices());
        out.put("hotKeywords", adminKeywords());
        return out;
    }

    List<AdminBanner> adminBanners() {
        return db.query("""
                SELECT id,tag,title,subtitle,cta,tone,link_url,is_tab,sort,enabled,created_at,updated_at
                FROM ops_banner ORDER BY sort ASC, id ASC
                """, (rs, i) -> new AdminBanner(
                String.valueOf(rs.getLong("id")), rs.getString("tag"), rs.getString("title"),
                rs.getString("subtitle"), rs.getString("cta"), rs.getString("tone"),
                rs.getString("link_url"), rs.getInt("is_tab") != 0, rs.getInt("sort"),
                rs.getInt("enabled") != 0, rs.getObject("created_at"), rs.getObject("updated_at")));
    }

    List<AdminNotice> adminNotices() {
        return db.query("""
                SELECT id,content,sort,enabled,created_at,updated_at FROM ops_notice ORDER BY sort ASC, id ASC
                """, (rs, i) -> new AdminNotice(
                String.valueOf(rs.getLong("id")), rs.getString("content"), rs.getInt("sort"),
                rs.getInt("enabled") != 0, rs.getObject("created_at"), rs.getObject("updated_at")));
    }

    List<AdminKeyword> adminKeywords() {
        return db.query("""
                SELECT id,keyword,sort,enabled,created_at,updated_at FROM ops_hot_keyword ORDER BY sort ASC, id ASC
                """, (rs, i) -> new AdminKeyword(
                String.valueOf(rs.getLong("id")), rs.getString("keyword"), rs.getInt("sort"),
                rs.getInt("enabled") != 0, rs.getObject("created_at"), rs.getObject("updated_at")));
    }

    // ---------- Banner 维护 ----------

    record BannerReq(String tag, String title, String subtitle, String cta, String tone,
                     String linkUrl, Boolean tab, Integer sort, Boolean enabled) {}

    private record BannerFields(String tag, String title, String subtitle, String cta, String tone,
                                String linkUrl, boolean tab, int sort, boolean enabled) {}

    private BannerFields normalizeBanner(BannerReq req) {
        if (req == null) throw new BusinessException(ErrorCode.INVALID);
        String tag = required(req.tag(), 40, "角标文案");
        String title = required(req.title(), 80, "主标题");
        String subtitle = optional(req.subtitle(), 160, "副标题");
        String cta = required(req.cta(), 40, "行动文案");
        String tone = req.tone() == null || req.tone().isBlank() ? "b-green" : req.tone().trim();
        if (!TONES.contains(tone)) throw new BusinessException(ErrorCode.INVALID, "配色仅支持 b-green / b-clay / b-ink");
        String linkUrl = optional(req.linkUrl(), 200, "跳转路径");
        boolean tab = req.tab() != null && req.tab();
        if (!linkUrl.isEmpty()) {
            if (!linkUrl.startsWith("/pages/") || linkUrl.chars().anyMatch(Character::isWhitespace)
                    || linkUrl.contains("..")) {
                throw new BusinessException(ErrorCode.INVALID, "跳转路径需为小程序站内页面（以 /pages/ 开头）");
            }
        }
        if (tab) {
            if (!TAB_PAGES.contains(linkUrl)) {
                throw new BusinessException(ErrorCode.INVALID,
                        "底部 Tab 跳转仅支持 /pages/index、/pages/category、/pages/mine（不能带参数）");
            }
        }
        return new BannerFields(tag, title, subtitle, cta, tone, linkUrl, tab,
                sortOf(req.sort()), req.enabled() == null || req.enabled());
    }

    @Transactional
    AdminBanner createBanner(BannerReq req) {
        BannerFields f = normalizeBanner(req);
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO ops_banner(tag,title,subtitle,cta,tone,link_url,is_tab,sort,enabled)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """, new String[]{"id"});
            ps.setString(1, f.tag());
            ps.setString(2, f.title());
            ps.setString(3, f.subtitle());
            ps.setString(4, f.cta());
            ps.setString(5, f.tone());
            ps.setString(6, f.linkUrl());
            ps.setInt(7, f.tab() ? 1 : 0);
            ps.setInt(8, f.sort());
            ps.setInt(9, f.enabled() ? 1 : 0);
            return ps;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        refreshPublicCache();
        return bannerView(id);
    }

    @Transactional
    AdminBanner updateBanner(long id, BannerReq req) {
        BannerFields f = normalizeBanner(req);
        int rows = db.update("""
                UPDATE ops_banner SET tag=?,title=?,subtitle=?,cta=?,tone=?,link_url=?,is_tab=?,sort=?,enabled=?,
                       updated_at=CURRENT_TIMESTAMP(3)
                WHERE id=?
                """, f.tag(), f.title(), f.subtitle(), f.cta(), f.tone(), f.linkUrl(),
                f.tab() ? 1 : 0, f.sort(), f.enabled() ? 1 : 0, id);
        if (rows == 0) throw new BusinessException(ErrorCode.MISSING, "Banner 不存在");
        refreshPublicCache();
        return bannerView(id);
    }

    @Transactional
    Map<String, Object> deleteBanner(long id) {
        int rows = db.update("DELETE FROM ops_banner WHERE id=?", id);
        if (rows == 0) throw new BusinessException(ErrorCode.MISSING, "Banner 不存在");
        refreshPublicCache();
        return Map.of("deleted", true);
    }

    private AdminBanner bannerView(long id) {
        List<AdminBanner> rows = db.query("""
                SELECT id,tag,title,subtitle,cta,tone,link_url,is_tab,sort,enabled,created_at,updated_at
                FROM ops_banner WHERE id=?
                """, (rs, i) -> new AdminBanner(
                String.valueOf(rs.getLong("id")), rs.getString("tag"), rs.getString("title"),
                rs.getString("subtitle"), rs.getString("cta"), rs.getString("tone"),
                rs.getString("link_url"), rs.getInt("is_tab") != 0, rs.getInt("sort"),
                rs.getInt("enabled") != 0, rs.getObject("created_at"), rs.getObject("updated_at")), id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "Banner 不存在");
        return rows.get(0);
    }

    // ---------- 公告维护 ----------

    record NoticeReq(String content, Integer sort, Boolean enabled) {}

    @Transactional
    AdminNotice createNotice(NoticeReq req) {
        if (req == null) throw new BusinessException(ErrorCode.INVALID);
        String content = required(req.content(), 200, "公告内容");
        int sort = sortOf(req.sort());
        boolean enabled = req.enabled() == null || req.enabled();
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO ops_notice(content,sort,enabled) VALUES(?,?,?)", new String[]{"id"});
            ps.setString(1, content);
            ps.setInt(2, sort);
            ps.setInt(3, enabled ? 1 : 0);
            return ps;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        refreshPublicCache();
        return noticeView(id);
    }

    @Transactional
    AdminNotice updateNotice(long id, NoticeReq req) {
        if (req == null) throw new BusinessException(ErrorCode.INVALID);
        String content = required(req.content(), 200, "公告内容");
        int sort = sortOf(req.sort());
        boolean enabled = req.enabled() == null || req.enabled();
        int rows = db.update("""
                UPDATE ops_notice SET content=?,sort=?,enabled=?,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?
                """, content, sort, enabled ? 1 : 0, id);
        if (rows == 0) throw new BusinessException(ErrorCode.MISSING, "公告不存在");
        refreshPublicCache();
        return noticeView(id);
    }

    @Transactional
    Map<String, Object> deleteNotice(long id) {
        int rows = db.update("DELETE FROM ops_notice WHERE id=?", id);
        if (rows == 0) throw new BusinessException(ErrorCode.MISSING, "公告不存在");
        refreshPublicCache();
        return Map.of("deleted", true);
    }

    private AdminNotice noticeView(long id) {
        List<AdminNotice> rows = db.query("""
                SELECT id,content,sort,enabled,created_at,updated_at FROM ops_notice WHERE id=?
                """, (rs, i) -> new AdminNotice(
                String.valueOf(rs.getLong("id")), rs.getString("content"), rs.getInt("sort"),
                rs.getInt("enabled") != 0, rs.getObject("created_at"), rs.getObject("updated_at")), id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "公告不存在");
        return rows.get(0);
    }

    // ---------- 热搜词维护 ----------

    record KeywordReq(String keyword, Integer sort, Boolean enabled) {}

    @Transactional
    AdminKeyword createKeyword(KeywordReq req) {
        if (req == null) throw new BusinessException(ErrorCode.INVALID);
        String keyword = required(req.keyword(), 40, "热搜词");
        int sort = sortOf(req.sort());
        boolean enabled = req.enabled() == null || req.enabled();
        ensureKeywordUnique(keyword, 0L);
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement(
                    "INSERT INTO ops_hot_keyword(keyword,sort,enabled) VALUES(?,?,?)", new String[]{"id"});
            ps.setString(1, keyword);
            ps.setInt(2, sort);
            ps.setInt(3, enabled ? 1 : 0);
            return ps;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        refreshPublicCache();
        return keywordView(id);
    }

    @Transactional
    AdminKeyword updateKeyword(long id, KeywordReq req) {
        if (req == null) throw new BusinessException(ErrorCode.INVALID);
        String keyword = required(req.keyword(), 40, "热搜词");
        int sort = sortOf(req.sort());
        boolean enabled = req.enabled() == null || req.enabled();
        ensureKeywordUnique(keyword, id);
        int rows = db.update("""
                UPDATE ops_hot_keyword SET keyword=?,sort=?,enabled=?,updated_at=CURRENT_TIMESTAMP(3) WHERE id=?
                """, keyword, sort, enabled ? 1 : 0, id);
        if (rows == 0) throw new BusinessException(ErrorCode.MISSING, "热搜词不存在");
        refreshPublicCache();
        return keywordView(id);
    }

    @Transactional
    Map<String, Object> deleteKeyword(long id) {
        int rows = db.update("DELETE FROM ops_hot_keyword WHERE id=?", id);
        if (rows == 0) throw new BusinessException(ErrorCode.MISSING, "热搜词不存在");
        refreshPublicCache();
        return Map.of("deleted", true);
    }

    private AdminKeyword keywordView(long id) {
        List<AdminKeyword> rows = db.query("""
                SELECT id,keyword,sort,enabled,created_at,updated_at FROM ops_hot_keyword WHERE id=?
                """, (rs, i) -> new AdminKeyword(
                String.valueOf(rs.getLong("id")), rs.getString("keyword"), rs.getInt("sort"),
                rs.getInt("enabled") != 0, rs.getObject("created_at"), rs.getObject("updated_at")), id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "热搜词不存在");
        return rows.get(0);
    }

    private void ensureKeywordUnique(String keyword, long excludeId) {
        Integer n = db.queryForObject(
                "SELECT COUNT(*) FROM ops_hot_keyword WHERE keyword=? AND id<>?", Integer.class, keyword, excludeId);
        if (n != null && n > 0) throw new BusinessException(ErrorCode.CONFLICT, "热搜词已存在：" + keyword);
    }

    // ---------- 通用校验 ----------

    private static String required(String v, int max, String label) {
        String s = v == null ? "" : v.trim();
        if (s.isEmpty()) throw new BusinessException(ErrorCode.INVALID, label + "不能为空");
        if (s.length() > max) throw new BusinessException(ErrorCode.INVALID, label + "最多 " + max + " 个字");
        return s;
    }

    private static String optional(String v, int max, String label) {
        String s = v == null ? "" : v.trim();
        if (s.length() > max) throw new BusinessException(ErrorCode.INVALID, label + "最多 " + max + " 个字");
        return s;
    }

    private static int sortOf(Integer sort) {
        int s = sort == null ? 0 : sort;
        if (s < 0 || s > MAX_SORT) throw new BusinessException(ErrorCode.INVALID, "排序值需在 0~" + MAX_SORT + " 之间");
        return s;
    }

    /** 公开内容缓存按 ops 版本号整体失效；Redis 异常时只记录日志，最多 3 分钟自然过期。 */
    private void refreshPublicCache() {
        if (!cache.enabled()) return;
        try {
            cache.bumpVersion("ops");
        } catch (Exception e) {
            log.warn("运营配置缓存刷新失败（最迟 3 分钟后自动过期）：{}", e.getMessage());
        }
    }
}
