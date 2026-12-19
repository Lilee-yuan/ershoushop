package cn.shiguang.product;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 商品查询：分类树、列表、详情（图书/服装双模板）、首页聚合。公开只读，不校验登录。 */
@Service
class ProductService {
    private final JdbcTemplate db;
    private final CacheService cache;

    ProductService(JdbcTemplate db, CacheService cache) { this.db = db; this.cache = cache; }

    /** 商品卡片（列表/首页共用）。 */
    record Goods(String id, String type, String title, String subTitle, String mainImage,
                 String price, String marketPrice, boolean soldOut) {}

    /** 分类节点。 */
    record Cat(String id, String name, List<Cat> children) {}

    /** 分页结果。 */
    record Page(List<Goods> items, long total, int page, int size) {}

    // ---------- 分类树 ----------

    List<Cat> categories() {
        return cache.orLoad("categories", CategoryTree.class, Duration.ofMinutes(10), this::loadCategories).list;
    }

    record CategoryTree(List<Cat> list) {}

    private CategoryTree loadCategories() {
        List<Map<String, Object>> rows = db.queryForList(
            "SELECT id,name,parent_id FROM category ORDER BY id");
        // 先建立 id -> (name, parent) 索引，再按 parent 分组，递归组装树。
        Map<Long, String> name = new HashMap<>();
        Map<Long, Long> parent = new HashMap<>();
        for (var r : rows) {
            long id = ((Number) r.get("id")).longValue();
            name.put(id, String.valueOf(r.get("name")));
            parent.put(id, r.get("parent_id") == null ? 0L : ((Number) r.get("parent_id")).longValue());
        }
        Map<Long, List<Long>> children = new HashMap<>();
        for (long id : name.keySet()) {
            long p = parent.get(id);
            if (p != 0) children.computeIfAbsent(p, k -> new ArrayList<>()).add(id);
        }
        List<Cat> roots = new ArrayList<>();
        for (long id : name.keySet()) {
            if (parent.get(id) == 0) roots.add(build(id, name, children));
        }
        return new CategoryTree(roots);
    }

    private Cat build(long id, Map<Long, String> name, Map<Long, List<Long>> children) {
        List<Cat> kids = children.getOrDefault(id, List.of()).stream()
                .map(k -> build(k, name, children)).collect(Collectors.toList());
        return new Cat(String.valueOf(id), name.get(id), kids);
    }

    // ---------- 商品列表 / 搜索 ----------

    Page list(String keyword, Long categoryId, int page, int size) {
        String kw = keyword == null ? "" : keyword.trim();
        String key = "list:v" + cache.version("catalog") + ":" + kw + ":" + (categoryId == null ? "all" : categoryId)
                + ":" + page + ":" + size;
        return cache.orLoad(key, Page.class, Duration.ofMinutes(2), () -> loadList(kw.isEmpty() ? null : kw, categoryId, page, size));
    }

    private Page loadList(String keyword, Long categoryId, int page, int size) {
        StringBuilder where = new StringBuilder("p.status='ON_SALE' AND p.deleted=FALSE");
        List<Object> args = new ArrayList<>();
        if (categoryId != null) {
            where.append(" AND (p.category_id=? OR p.category_id IN (SELECT id FROM category WHERE parent_id=?))");
            args.add(categoryId); args.add(categoryId);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND MATCH(p.title,p.sub_title) AGAINST(? IN BOOLEAN MODE)");
            args.add(keyword.trim());
        }
        long total = db.queryForObject("SELECT COUNT(*) FROM product p WHERE " + where, Long.class, args.toArray());
        int offset = (page - 1) * size;
        List<Long> ids = db.queryForList(
            "SELECT p.id FROM product p WHERE " + where + " ORDER BY p.published_at DESC, p.id DESC LIMIT ? OFFSET ?",
            Long.class, append(args, size, offset).toArray());
        List<Goods> items = goods(ids);
        return new Page(items, total, page, size);
    }

    private List<Object> append(List<Object> args, Object... more) {
        List<Object> out = new ArrayList<>(args);
        out.addAll(Arrays.asList(more));
        return out;
    }

    // ---------- 独立搜索端点 ----------

    /** 搜索：关键词必填，价格区间与品相筛选（品相仅图书，需有可售库存），排序 newest/price_asc/price_desc。 */
    Page search(String keyword, BigDecimal minPrice, BigDecimal maxPrice, String grade, String sort, int page, int size) {
        if (keyword == null || keyword.isBlank()) throw new BusinessException(ErrorCode.INVALID);
        if (!List.of("newest", "price_asc", "price_desc").contains(sort))
            throw new BusinessException(ErrorCode.INVALID);
        boolean byGrade = grade != null && !grade.isBlank();
        if (byGrade && !List.of("NEW", "LIKE_NEW", "GOOD", "ACCEPTABLE").contains(grade))
            throw new BusinessException(ErrorCode.INVALID);
        if (minPrice != null && minPrice.signum() < 0) throw new BusinessException(ErrorCode.INVALID);
        if (maxPrice != null && maxPrice.signum() < 0) throw new BusinessException(ErrorCode.INVALID);
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0)
            throw new BusinessException(ErrorCode.INVALID);
        String kw = keyword.trim();
        String key = "search:v" + cache.version("catalog") + ":" + kw + ":" + minPrice + ":" + maxPrice + ":"
                + (byGrade ? grade : "all") + ":" + sort + ":" + page + ":" + size;
        return cache.orLoad(key, Page.class, Duration.ofMinutes(2),
                () -> loadSearch(kw, minPrice, maxPrice, grade, byGrade, sort, page, size));
    }

    private Page loadSearch(String keyword, BigDecimal minPrice, BigDecimal maxPrice, String grade, boolean byGrade,
                            String sort, int page, int size) {
        // 展示价口径与列表卡片一致：图书取最低 SKU 价，服装取商品售价。
        StringBuilder where = new StringBuilder(
            "p.status='ON_SALE' AND p.deleted=FALSE AND MATCH(p.title,p.sub_title) AGAINST(? IN BOOLEAN MODE)");
        List<Object> args = new ArrayList<>();
        args.add(keyword);
        if (minPrice != null) { where.append(" AND COALESCE(b.dprice,p.sale_price)>=?"); args.add(minPrice); }
        if (maxPrice != null) { where.append(" AND COALESCE(b.dprice,p.sale_price)<=?"); args.add(maxPrice); }
        if (byGrade) {
            where.append(" AND p.product_type='BOOK' AND EXISTS(")
                .append("SELECT 1 FROM book_sku s WHERE s.product_id=p.id AND s.grade=? AND s.stock_qty>0)");
            args.add(grade);
        }
        String from = """
            FROM product p
            LEFT JOIN (SELECT product_id, MIN(sale_price) AS dprice FROM book_sku GROUP BY product_id) b
              ON b.product_id=p.id
            """;
        long total = db.queryForObject("SELECT COUNT(*) " + from + " WHERE " + where, Long.class, args.toArray());
        String order = switch (sort) {
            case "price_asc" -> "COALESCE(b.dprice,p.sale_price) ASC, p.id ASC";
            case "price_desc" -> "COALESCE(b.dprice,p.sale_price) DESC, p.id DESC";
            default -> "p.published_at DESC, p.id DESC";
        };
        int offset = (page - 1) * size;
        List<Long> ids = db.queryForList(
            "SELECT p.id " + from + " WHERE " + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            Long.class, append(args, size, offset).toArray());
        return new Page(goods(ids), total, page, size);
    }

    /** 批量加载商品卡片，防 N+1：图书一次查最低价，服装一次查库存状态。 */
    List<Goods> goods(List<Long> ids) {
        if (ids.isEmpty()) return List.of();
        Map<Long, Map<String, Object>> map = new LinkedHashMap<>();
        String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        for (var r : db.queryForList("""
                SELECT id,product_type,title,sub_title,main_image,sale_price,market_price,stock_mode
                FROM product WHERE id IN (%s)
                """.formatted(in))) {
            long id = ((Number) r.get("id")).longValue();
            map.put(id, r);
        }
        // 图书最低价（含库存判断）
        Map<Long, String> bookPrice = new HashMap<>();
        Map<Long, Boolean> bookSoldOut = new HashMap<>();
        for (var r : db.queryForList("""
                SELECT product_id, MIN(sale_price) AS min_price, SUM(stock_qty) AS qty
                FROM book_sku WHERE product_id IN (%s) GROUP BY product_id
                """.formatted(in))) {
            long pid = ((Number) r.get("product_id")).longValue();
            bookPrice.put(pid, r.get("min_price").toString());
            bookSoldOut.put(pid, ((Number) r.get("qty")).longValue() <= 0);
        }
        // 服装库存状态
        Map<Long, Boolean> clothingSoldOut = new HashMap<>();
        for (var r : db.queryForList("""
                SELECT product_id, COUNT(*) AS qty FROM clothing_item
                WHERE product_id IN (%s) AND status='IN_STOCK' GROUP BY product_id
                """.formatted(in))) {
            long pid = ((Number) r.get("product_id")).longValue();
            clothingSoldOut.put(pid, ((Number) r.get("qty")).longValue() <= 0);
        }
        List<Goods> out = new ArrayList<>();
        for (long id : ids) {
            Map<String, Object> r = map.get(id);
            if (r == null) continue;
            String type = String.valueOf(r.get("product_type"));
            boolean soldOut = type.equals("BOOK") ? bookSoldOut.getOrDefault(id, true)
                                                  : clothingSoldOut.getOrDefault(id, true);
            String price = type.equals("BOOK") ? bookPrice.getOrDefault(id, str(r.get("sale_price")))
                                               : str(r.get("sale_price"));
            out.add(new Goods(
                String.valueOf(id), type, str(r.get("title")), strOrNull(r.get("sub_title")),
                strOrNull(r.get("main_image")), price, strOrNull(r.get("market_price")), soldOut));
        }
        return out;
    }

    // ---------- 详情 ----------

    Map<String, Object> detail(long id) {
        // 详情 5 分钟 + 抖动；热点商品自动延长 TTL；不存在（MISSING）写入空值哨兵 60s 防穿透。
        Detail d = cache.orLoad("detail:" + id, Detail.class, Duration.ofMinutes(5), () -> {
            try {
                return loadDetail(id);
            } catch (BusinessException e) {
                if (e.code() == ErrorCode.MISSING) return null;
                throw e;
            }
        });
        if (d == null) throw new BusinessException(ErrorCode.MISSING);
        return d.data;
    }

    record Detail(Map<String, Object> data) {}

    private Detail loadDetail(long id) {
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT id,product_type,title,sub_title,description,category_id,main_image,sale_price,market_price,stock_mode,status,deleted
                FROM product WHERE id=?
                """, id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Map<String, Object> p = rows.get(0);
        String type = String.valueOf(p.get("product_type"));
        boolean deleted = asBool(p.get("deleted"));
        if (deleted || !"ON_SALE".equals(String.valueOf(p.get("status")))) throw new BusinessException(ErrorCode.MISSING);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", String.valueOf(id));
        data.put("type", type);
        data.put("title", p.get("title"));
        data.put("subTitle", p.get("sub_title"));
        data.put("description", p.get("description"));
        data.put("salePrice", p.get("sale_price"));
        data.put("marketPrice", p.get("market_price"));
        data.put("mainImage", p.get("main_image"));

        if (type.equals("BOOK")) {
            Map<String, Object> book = new LinkedHashMap<>();
            List<Map<String, Object>> isbnRows = db.queryForList("""
                    SELECT b.isbn FROM book_product b WHERE b.product_id=?
                    """, id);
            if (!isbnRows.isEmpty()) {
                String isbn = String.valueOf(isbnRows.get(0).get("isbn"));
                var m = db.queryForList("""
                        SELECT author,publisher,publish_month,edition,intro,title
                        FROM book_isbn_master WHERE isbn=?
                        """, isbn);
                if (!m.isEmpty()) {
                    var mm = m.get(0);
                    book.put("author", mm.get("author"));
                    book.put("publisher", mm.get("publisher"));
                    book.put("publishMonth", mm.get("publish_month"));
                    book.put("edition", mm.get("edition"));
                    book.put("intro", mm.get("intro"));
                }
            }
            data.put("book", book);
            List<Map<String, Object>> skus = db.queryForList("""
                    SELECT sku_id,grade,sale_price,stock_qty FROM book_sku
                    WHERE product_id=? ORDER BY FIELD(grade,'NEW','LIKE_NEW','GOOD','ACCEPTABLE')
                    """, id).stream().map(r -> {
                        Map<String, Object> s = new LinkedHashMap<>();
                        s.put("skuId", String.valueOf(r.get("sku_id")));
                        s.put("grade", r.get("grade"));
                        s.put("salePrice", r.get("sale_price"));
                        s.put("stockQty", r.get("stock_qty"));
                        return s;
                    }).collect(Collectors.toList());
            data.put("skus", skus);
            data.put("soldOut", skus.isEmpty() || skus.stream()
                    .allMatch(s -> ((Number) s.get("stockQty")).intValue() <= 0));
        } else { // CLOTHING
            var c = db.queryForList("""
                    SELECT item_code,kind,brand,color,material,size,grade,flaw_desc,status
                    FROM clothing_item WHERE product_id=? LIMIT 1
                    """, id);
            if (!c.isEmpty()) {
                var cc = c.get(0);
                Map<String, Object> clothing = new LinkedHashMap<>();
                clothing.put("itemCode", cc.get("item_code"));
                clothing.put("kind", cc.get("kind"));
                clothing.put("brand", cc.get("brand"));
                clothing.put("color", cc.get("color"));
                clothing.put("material", cc.get("material"));
                clothing.put("size", cc.get("size"));
                clothing.put("grade", cc.get("grade"));
                clothing.put("flawDesc", cc.get("flaw_desc"));
                data.put("clothing", clothing);
                data.put("soldOut", !"IN_STOCK".equals(String.valueOf(cc.get("status"))));
            } else {
                data.put("soldOut", true);
            }
        }
        return new Detail(data);
    }

    // ---------- 相似推荐 ----------

    record Recs(List<Goods> items) {}

    /** 商品相似推荐：同分类优先，其次同类型，按销量/上新排序，过滤已售罄与无库存，最多 6 个。 */
    List<Goods> recommendations(long id) {
        List<Map<String, Object>> cur = db.queryForList(
                "SELECT category_id FROM product WHERE id=? AND deleted=FALSE", id);
        if (cur.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Object categoryId = cur.get(0).get("category_id");
        Recs recs = cache.orLoad("recs:v" + cache.version("catalog") + ":" + id, Recs.class,
                Duration.ofMinutes(2), () -> new Recs(loadRecommendations(id, categoryId)));
        return recs == null ? List.of() : recs.items;
    }

    private List<Goods> loadRecommendations(long id, Object categoryId) {
        List<Long> ids = db.queryForList("""
                SELECT id FROM product
                WHERE status='ON_SALE' AND deleted=FALSE AND id<>?
                ORDER BY CASE WHEN category_id=? THEN 0 ELSE 1 END,
                         sales_count DESC, published_at DESC, id DESC
                LIMIT 16
                """, Long.class, id, categoryId);
        List<Goods> out = new ArrayList<>();
        for (Goods g : goods(ids)) {
            if (!g.soldOut()) {
                out.add(g);
                if (out.size() >= 6) break;
            }
        }
        return out;
    }

    // ---------- 首页聚合 ----------

    Map<String, Object> home() {
        return cache.orLoad("home", Home.class, Duration.ofMinutes(5), this::loadHome).data;
    }

    record Home(Map<String, Object> data) {}

    private Home loadHome() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("categories", categories());
        data.put("hot", hot());
        data.put("newest", newest());
        return new Home(data);
    }

    record Hot(List<Goods> items) {}

    /** 热销榜缓存 30 分钟（商品变更时由 CacheInvalidator 删除 hot 键）。 */
    private List<Goods> hot() {
        Hot h = cache.orLoad("hot", Hot.class, Duration.ofMinutes(30), () -> new Hot(loadHot()));
        return h == null ? List.of() : h.items;
    }

    private List<Goods> loadHot() {
        List<Long> ids = db.queryForList("""
                SELECT id FROM product WHERE status='ON_SALE' AND deleted=FALSE
                ORDER BY sales_count DESC, published_at DESC LIMIT 10
                """, Long.class);
        return goods(ids);
    }

    private List<Goods> newest() {
        List<Long> ids = db.queryForList("""
                SELECT id FROM product WHERE status='ON_SALE' AND deleted=FALSE
                ORDER BY published_at DESC, id DESC LIMIT 10
                """, Long.class);
        return goods(ids);
    }

    // ---------- 工具 ----------

    private String str(Object o) { return o == null ? null : String.valueOf(o); }
    private String strOrNull(Object o) { return o == null ? null : String.valueOf(o); }

    /** MySQL BOOLEAN(TINYINT) 经 JDBC 返回 Boolean 或 Number，统一解析。 */
    private boolean asBool(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return !"0".equals(String.valueOf(o)) && !"false".equalsIgnoreCase(String.valueOf(o));
    }
}
