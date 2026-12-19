package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.CacheService;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.ProductChangedEvent;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阶段十三 · 管理端商品管理（自营二手图书/服装）：
 * 回收结算与 AI 管线产生的草稿商品，在这里补齐图片/文案/售价/分类，完成内容审核后上架；并支持下架、
 * 重新上架、图书库存盘点与分类维护。
 *
 * 规则复用阶段九：
 *  - 标题/描述改动走内容待审版本（content_version+1、pending_*），审核通过后才在发布时覆盖正式字段；
 *  - 分类/主图/售价/服装属性等资料字段直接生效（发布前仍会做商品级校验：主图、库存/单品在库、材质、瑕疵披露）；
 *  - 所有上架/重新上架最终调用 {@link PublishService#publish(long)}：校验库存、品相、未核实主张；
 *  - 商品变更后发 ProductChangedEvent，由缓存失效器在事务提交后清理前台缓存。
 */
@Service
class CatalogAdminService {
    private static final BigDecimal MAX_PRICE = new BigDecimal("999999.99");
    private static final List<String> GRADES = List.of("NEW", "LIKE_NEW", "GOOD", "ACCEPTABLE");

    private final JdbcTemplate db;
    private final GoodsContentService content;
    private final ContentReviewService reviews;
    private final PublishService publish;
    private final ApplicationEventPublisher events;
    private final CacheService cache;

    CatalogAdminService(JdbcTemplate db, GoodsContentService content, ContentReviewService reviews,
                        PublishService publish, ApplicationEventPublisher events,
                        ObjectProvider<CacheService> cacheProvider) {
        this.db = db;
        this.content = content;
        this.reviews = reviews;
        this.publish = publish;
        this.events = events;
        this.cache = cacheProvider == null ? null : cacheProvider.getIfAvailable();
    }

    record SkuPrice(Long skuId, BigDecimal salePrice) {}

    record UpdateReq(String title, String subTitle, String description, Long categoryId, String mainImage,
                     BigDecimal salePrice, BigDecimal marketPrice, List<SkuPrice> skus,
                     String clothingKind, String clothingBrand, String clothingColor, String clothingMaterial,
                     String clothingSize, String clothingGrade, String clothingFlawDesc) {}

    record StockAdjustReq(Long skuId, Integer delta, String reason) {}

    record CategoryReq(Long parentId, String name) {}

    // ---------- 商品列表 ----------

    /** 管理端商品列表：状态/类型/分类/关键词（标题、商品编码、ISBN、单品编码）筛选，分页。 */
    Map<String, Object> list(String status, String type, Long categoryId, String keyword, int page, int size) {
        if (page < 1) page = 1;
        if (size < 1 || size > 100) size = 20;
        StringBuilder where = new StringBuilder("p.deleted=FALSE");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            if (!List.of("DRAFT", "ON_SALE", "OFF_SHELF").contains(status)) {
                throw new BusinessException(ErrorCode.INVALID, "status 只支持 DRAFT/ON_SALE/OFF_SHELF/ALL");
            }
            where.append(" AND p.status=?");
            args.add(status);
        }
        if (type != null && !type.isBlank() && !"ALL".equals(type)) {
            if (!List.of("BOOK", "CLOTHING").contains(type)) {
                throw new BusinessException(ErrorCode.INVALID, "type 只支持 BOOK/CLOTHING/ALL");
            }
            where.append(" AND p.product_type=?");
            args.add(type);
        }
        if (categoryId != null) {
            where.append(" AND (p.category_id=? OR p.category_id IN (SELECT id FROM category WHERE parent_id=?))");
            args.add(categoryId);
            args.add(categoryId);
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim() + "%";
            where.append("""
                 AND (p.title LIKE ? OR p.product_code LIKE ?
                      OR EXISTS (SELECT 1 FROM book_product bp WHERE bp.product_id=p.id AND bp.isbn LIKE ?)
                      OR EXISTS (SELECT 1 FROM book_sku bs WHERE bs.product_id=p.id AND bs.isbn LIKE ?)
                      OR EXISTS (SELECT 1 FROM clothing_item ci WHERE ci.product_id=p.id AND ci.item_code LIKE ?))
                """);
            for (int i = 0; i < 5; i++) args.add(like);
        }
        Long totalBoxed = db.queryForObject("SELECT COUNT(*) FROM product p WHERE " + where, Long.class, args.toArray());
        long total = totalBoxed == null ? 0L : totalBoxed;
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        List<Map<String, Object>> rows = db.queryForList("""
            SELECT p.id,p.product_code,p.product_type,p.title,p.main_image,p.sale_price,p.market_price,p.status,
                   p.source,p.inbound_status,p.published_at,p.created_at,c.name AS category_name,
                   CASE WHEN p.product_type='BOOK'
                        THEN (SELECT COALESCE(SUM(s.stock_qty),0) FROM book_sku s WHERE s.product_id=p.id)
                        ELSE (SELECT COUNT(*) FROM clothing_item ci WHERE ci.product_id=p.id AND ci.status='IN_STOCK')
                   END AS stock_qty,
                   CASE WHEN p.product_type='BOOK'
                        THEN (SELECT MIN(s.sale_price) FROM book_sku s WHERE s.product_id=p.id)
                        ELSE p.sale_price
                   END AS display_price,
                   (SELECT ci.status FROM clothing_item ci WHERE ci.product_id=p.id LIMIT 1) AS clothing_status,
                   (SELECT COUNT(*) FROM ai_review_task r WHERE r.product_id=p.id AND r.review_type IN ('CONTENT','MANUAL')
                      AND r.invalidated=FALSE AND r.result IS NULL) AS pending_reviews
            FROM product p LEFT JOIN category c ON c.id=p.category_id
            WHERE """ + " " + where + " ORDER BY p.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (var r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", num(r.get("id")));
            m.put("productCode", r.get("product_code"));
            m.put("productType", r.get("product_type"));
            m.put("title", r.get("title"));
            m.put("mainImage", r.get("main_image"));
            m.put("categoryName", r.get("category_name"));
            m.put("displayPrice", r.get("display_price") != null ? r.get("display_price") : r.get("sale_price"));
            m.put("marketPrice", r.get("market_price"));
            m.put("stockQty", r.get("stock_qty") == null ? 0 : num(r.get("stock_qty")).intValue());
            m.put("status", r.get("status"));
            m.put("source", r.get("source"));
            m.put("inboundStatus", r.get("inbound_status"));
            m.put("clothingStatus", r.get("clothing_status"));
            m.put("pendingReviewCount", r.get("pending_reviews") == null ? 0L : num(r.get("pending_reviews")).longValue());
            m.put("publishedAt", time(r.get("published_at")));
            m.put("createdAt", time(r.get("created_at")));
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    // ---------- 商品详情（含上架检查清单） ----------

    Map<String, Object> detail(long productId) {
        var pRows = db.queryForList("""
            SELECT p.id,p.product_code,p.product_type,p.title,p.sub_title,p.description,p.category_id,
                   p.main_image,p.sale_price,p.market_price,p.stock_mode,p.status,p.source,p.published_at,
                   p.created_at,p.updated_at,p.content_version,p.pending_title,p.pending_desc,p.pending_attrs,
                   p.pending_hash,p.approved_content_version,p.approved_hash,p.published_content_version,
                   p.inbound_status,p.inbound_confirmed_at,c.name AS category_name
            FROM product p LEFT JOIN category c ON c.id=p.category_id
            WHERE p.id=? AND p.deleted=FALSE
            """, productId);
        if (pRows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = pRows.get(0);
        String type = String.valueOf(p.get("product_type"));
        String status = String.valueOf(p.get("status"));
        BigDecimal salePrice = p.get("sale_price") == null ? null : new BigDecimal(String.valueOf(p.get("sale_price")));

        Map<String, Object> book = null;
        Map<String, Object> clothing = null;
        List<Map<String, Object>> skus = new ArrayList<>();
        int stockTotal = 0;
        if ("BOOK".equals(type)) {
            String isbn = firstString("SELECT isbn FROM book_product WHERE product_id=? LIMIT 1", productId);
            book = new LinkedHashMap<>();
            book.put("isbn", isbn);
            if (isbn != null) {
                var masters = db.queryForList("""
                    SELECT title,author,publisher,publish_month,edition,intro,data_status FROM book_isbn_master WHERE isbn=?
                    """, isbn);
                if (!masters.isEmpty()) {
                    var mm = masters.get(0);
                    book.put("masterTitle", mm.get("title"));
                    book.put("author", mm.get("author"));
                    book.put("publisher", mm.get("publisher"));
                    book.put("publishMonth", mm.get("publish_month"));
                    book.put("edition", mm.get("edition"));
                    book.put("intro", mm.get("intro"));
                    book.put("masterStatus", mm.get("data_status"));
                }
            }
            for (var r : db.queryForList("""
                    SELECT sku_id,isbn,grade,sale_price,stock_qty,locked_qty FROM book_sku
                    WHERE product_id=?
                    ORDER BY CASE grade WHEN 'NEW' THEN 1 WHEN 'LIKE_NEW' THEN 2 WHEN 'GOOD' THEN 3
                                        WHEN 'ACCEPTABLE' THEN 4 ELSE 5 END, sku_id
                    """, productId)) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("skuId", num(r.get("sku_id")));
                s.put("isbn", r.get("isbn"));
                s.put("grade", r.get("grade"));
                s.put("salePrice", r.get("sale_price"));
                s.put("stockQty", r.get("stock_qty") == null ? 0 : num(r.get("stock_qty")).intValue());
                s.put("lockedQty", r.get("locked_qty") == null ? 0 : num(r.get("locked_qty")).intValue());
                stockTotal += ((Number) s.get("stockQty")).intValue();
                skus.add(s);
            }
            book.put("skus", skus);
            BigDecimal min = db.queryForObject("SELECT MIN(sale_price) FROM book_sku WHERE product_id=?", BigDecimal.class, productId);
            if (min != null) salePrice = min;
        } else {
            var ci = db.queryForList("""
                SELECT item_code,kind,brand,color,material,size,grade,flaw_desc,status
                FROM clothing_item WHERE product_id=? LIMIT 1
                """, productId);
            if (!ci.isEmpty()) {
                var c = ci.get(0);
                clothing = new LinkedHashMap<>();
                clothing.put("itemCode", c.get("item_code"));
                clothing.put("kind", c.get("kind"));
                clothing.put("brand", c.get("brand"));
                clothing.put("color", c.get("color"));
                clothing.put("material", c.get("material"));
                clothing.put("size", c.get("size"));
                clothing.put("grade", c.get("grade"));
                clothing.put("flawDesc", c.get("flaw_desc"));
                clothing.put("status", c.get("status"));
                if ("IN_STOCK".equals(String.valueOf(c.get("status")))) stockTotal = 1;
            }
        }

        Map<String, Object> recycle = null;
        var ri = db.queryForList("""
            SELECT ri.recycle_order_id,ro.order_no,ri.actual_grade,ri.deal_price,ri.flaw_desc,ri.clothing_desc
            FROM recycle_item ri JOIN recycle_order ro ON ro.id=ri.recycle_order_id
            WHERE ri.product_id=? ORDER BY ri.id DESC LIMIT 1
            """, productId);
        if (!ri.isEmpty()) {
            var r = ri.get(0);
            recycle = new LinkedHashMap<>();
            recycle.put("recycleOrderId", num(r.get("recycle_order_id")));
            recycle.put("orderNo", r.get("order_no"));
            recycle.put("actualGrade", r.get("actual_grade"));
            recycle.put("dealPrice", r.get("deal_price"));
            recycle.put("flawDesc", r.get("flaw_desc"));
        }

        boolean hasPending = p.get("pending_hash") != null;
        int contentVersion = p.get("content_version") == null ? 0 : num(p.get("content_version")).intValue();
        Integer publishedVersion = p.get("published_content_version") == null ? null
            : num(p.get("published_content_version")).intValue();
        boolean approved = pendingApproved(p);
        Long latestReviewId = latestPendingReview(productId);

        Map<String, Object> contentInfo = new LinkedHashMap<>();
        contentInfo.put("version", contentVersion);
        contentInfo.put("hasPending", hasPending);
        contentInfo.put("pendingTitle", p.get("pending_title"));
        contentInfo.put("pendingDesc", p.get("pending_desc"));
        contentInfo.put("pendingApproved", approved);
        contentInfo.put("publishedVersion", publishedVersion);
        contentInfo.put("latestReviewId", latestReviewId);

        List<String> issues = compileIssues(p, book, clothing, skus);
        boolean canPublish = ("DRAFT".equals(status) || "OFF_SHELF".equals(status)) && issues.isEmpty();
        boolean canPublishRevision = "ON_SALE".equals(status) && approved
            && (publishedVersion == null || contentVersion > publishedVersion);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", num(p.get("id")));
        out.put("productCode", p.get("product_code"));
        out.put("productType", type);
        out.put("title", p.get("title"));
        out.put("subTitle", p.get("sub_title"));
        out.put("description", p.get("description"));
        out.put("categoryId", p.get("category_id") == null ? null : num(p.get("category_id")));
        out.put("categoryName", p.get("category_name"));
        out.put("mainImage", p.get("main_image"));
        out.put("salePrice", salePrice);
        out.put("marketPrice", p.get("market_price"));
        out.put("stockMode", p.get("stock_mode"));
        out.put("status", status);
        out.put("source", p.get("source"));
        out.put("inboundStatus", p.get("inbound_status"));
        out.put("publishedAt", time(p.get("published_at")));
        out.put("createdAt", time(p.get("created_at")));
        out.put("updatedAt", time(p.get("updated_at")));
        out.put("stockTotal", stockTotal);
        out.put("content", contentInfo);
        out.put("book", book);
        out.put("clothing", clothing);
        out.put("recycle", recycle);
        out.put("issues", issues);
        out.put("canPublish", canPublish);
        out.put("canPublishRevision", canPublishRevision);
        out.put("canTakeOffShelf", "ON_SALE".equals(status));
        return out;
    }

    // ---------- 保存商品资料 / 送审内容 ----------

    @Transactional
    Map<String, Object> update(long productId, UpdateReq req, long operatorId) {
        applyUpdate(productId, req);
        return detail(productId);
    }

    /**
     * 保存商品资料：分类、主图、划线价、售价、图书 SKU 售价、服装属性/品相/瑕疵直接落正式字段；
     * 标题/描述有变化时转成新的待审内容版本（不直接覆盖正式标题/描述，需审核通过后发布）。
     * @return 标题或描述是否发生变化（即是否新生成待审内容版本）
     */
    private boolean applyUpdate(long productId, UpdateReq req) {
        if (req == null) throw new BusinessException(ErrorCode.INVALID, "请求内容不能为空");
        var rows = db.queryForList("""
            SELECT id,product_type,status,title,description,sub_title,category_id,main_image,sale_price,market_price,
                   pending_title,pending_desc,pending_hash,content_version
            FROM product WHERE id=? AND deleted=FALSE FOR UPDATE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        String type = String.valueOf(p.get("product_type"));

        // 1) 标题 / 描述：与当前生效版本（待审优先，否则正式）比较，变化则生成待审版本。
        String title = trimToNull(req.title());
        if (title == null) throw new BusinessException(ErrorCode.INVALID, "商品标题不能为空");
        if (title.length() > 30) {
            throw new BusinessException(ErrorCode.INVALID, "商品标题不能超过 30 字（当前 " + title.length() + " 字）");
        }
        String desc = req.description() == null ? "" : req.description().trim();
        String curTitle = p.get("pending_title") != null
            ? String.valueOf(p.get("pending_title")) : String.valueOf(p.get("title"));
        String curDesc = p.get("pending_desc") != null
            ? String.valueOf(p.get("pending_desc"))
            : (p.get("description") == null ? "" : String.valueOf(p.get("description")));
        boolean contentChanged = !title.equals(curTitle.trim()) || !desc.equals(curDesc.trim());
        if (contentChanged) {
            if (desc.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "商品描述不能为空（需 150～250 字）");
            if (desc.length() < 150 || desc.length() > 250) {
                throw new BusinessException(ErrorCode.INVALID,
                    "商品描述字数需在 150～250 之间（当前 " + desc.length() + " 字）");
            }
        }

        // 2) 副标题、分类、主图、划线价。
        String subTitle = trimToNull(req.subTitle());
        if (subTitle != null && subTitle.length() > 255) {
            throw new BusinessException(ErrorCode.INVALID, "副标题不能超过 255 字");
        }
        Long categoryId = p.get("category_id") == null ? null : num(p.get("category_id")).longValue();
        if (req.categoryId() != null) {
            var cats = db.queryForList("""
                SELECT c.id,COALESCE(c.product_type,p.product_type) AS pt
                FROM category c LEFT JOIN category p ON p.id=c.parent_id WHERE c.id=?
                """, req.categoryId());
            if (cats.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "所选分类不存在");
            String pt = trimToNull(cats.get(0).get("pt"));
            if (pt == null || !pt.equals(type)) {
                throw new BusinessException(ErrorCode.INVALID,
                    "所选分类不属于" + ("BOOK".equals(type) ? "图书" : "服装") + "分类，请重新选择");
            }
            categoryId = req.categoryId();
        }
        if (categoryId == null) throw new BusinessException(ErrorCode.INVALID, "请选择商品分类");
        String mainImage = p.get("main_image") == null ? null : String.valueOf(p.get("main_image"));
        if (req.mainImage() != null) {
            String img = req.mainImage().trim();
            if (img.isEmpty()) {
                mainImage = null;
            } else {
                if (img.length() > 512 || !img.startsWith("/api/file/")) {
                    throw new BusinessException(ErrorCode.INVALID, "商品主图地址不合法，请重新上传商品图片");
                }
                mainImage = img;
            }
        }
        BigDecimal marketPrice = req.marketPrice();
        if (marketPrice != null) {
            if (marketPrice.signum() < 0 || marketPrice.compareTo(MAX_PRICE) > 0) {
                throw new BusinessException(ErrorCode.INVALID, "划线价需在 0～999999.99 之间");
            }
            marketPrice = marketPrice.setScale(2, RoundingMode.HALF_UP);
        }

        // 3) 售价：服装直接改商品售价；图书按 SKU 改价并把商品售价同步为最低 SKU 价。
        BigDecimal salePrice = p.get("sale_price") == null ? null : new BigDecimal(String.valueOf(p.get("sale_price")));
        if ("CLOTHING".equals(type)) {
            salePrice = validPrice(req.salePrice(), "商品售价");
        } else if (req.skus() != null) {
            if (req.skus().isEmpty()) throw new BusinessException(ErrorCode.INVALID, "请至少保留一个图书 SKU");
            for (SkuPrice sp : req.skus()) {
                if (sp == null || sp.skuId() == null) throw new BusinessException(ErrorCode.INVALID, "SKU 编号不能为空");
                BigDecimal price = validPrice(sp.salePrice(), "SKU 售价");
                int n = db.update("UPDATE book_sku SET sale_price=? WHERE sku_id=? AND product_id=?",
                    price, sp.skuId(), productId);
                if (n != 1) throw new BusinessException(ErrorCode.INVALID, "SKU " + sp.skuId() + " 不属于该商品，不能改价");
            }
        }
        if ("BOOK".equals(type)) {
            BigDecimal min = db.queryForObject("SELECT MIN(sale_price) FROM book_sku WHERE product_id=?", BigDecimal.class, productId);
            if (min == null) throw new BusinessException(ErrorCode.INVALID, "图书缺少 SKU，请先补齐品相与售价");
            salePrice = min;
        }

        // 4) 服装属性 / 品相 / 瑕疵披露（直接写入正式单品字段，发布时会校验齐全）。
        String kind = null, brand = null, color = null, material = null, size = null, grade = null, flaw = null;
        if ("CLOTHING".equals(type)) {
            var ci = db.queryForList("SELECT id FROM clothing_item WHERE product_id=? FOR UPDATE", productId);
            if (ci.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "服装单品信息不存在");
            kind = limit(trimToNull(req.clothingKind()), 64, "品类");
            brand = limit(trimToNull(req.clothingBrand()), 80, "品牌");
            color = limit(trimToNull(req.clothingColor()), 32, "颜色");
            material = limit(trimToNull(req.clothingMaterial()), 128, "材质");
            size = limit(trimToNull(req.clothingSize()), 32, "尺码");
            flaw = limit(trimToNull(req.clothingFlawDesc()), 500, "瑕疵披露");
            grade = trimToNull(req.clothingGrade());
            if (grade != null) {
                grade = grade.toUpperCase();
                if (!GRADES.contains(grade)) {
                    throw new BusinessException(ErrorCode.INVALID, "服装品相只支持 NEW/LIKE_NEW/GOOD/ACCEPTABLE");
                }
            }
            db.update("""
                UPDATE clothing_item SET kind=?,brand=?,color=?,material=?,size=?,grade=?,flaw_desc=?
                WHERE product_id=?
                """, kind, brand, color, material, size, grade, flaw, productId);
        }

        // 5) 落库商品资料字段（标题/描述不在此处覆盖正式字段）。
        db.update("""
            UPDATE product SET sub_title=?,category_id=?,main_image=?,market_price=?,sale_price=?,updated_at=NOW(3)
            WHERE id=?
            """, subTitle, categoryId, mainImage, marketPrice, salePrice, productId);

        // 6) 标题/描述变化：生成新的待审内容版本（旧待审/旧批准自动失效），由审核通过后发布生效。
        if (contentChanged) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("title", title);
            body.put("desc", desc);
            if ("CLOTHING".equals(type)) {
                Map<String, Object> attrs = new LinkedHashMap<>();
                attrs.put("kind", kind);
                attrs.put("brand", brand);
                attrs.put("color", color);
                attrs.put("material", material);
                attrs.put("size", size);
                body.put("attrs", attrs);
            }
            content.editPending(productId, body);
        }

        events.publishEvent(new ProductChangedEvent(productId));
        return contentChanged;
    }

    // ---------- 内容审核通过 / 上架 / 下架 ----------

    /** 审核通过当前待审内容版本（人工编辑/修正后的标题、描述）；已批准则幂等返回。 */
    @Transactional
    Map<String, Object> approve(long productId, long reviewerId) {
        var rows = db.queryForList("""
            SELECT pending_hash,approved_content_version,approved_hash,content_version,status
            FROM product WHERE id=? AND deleted=FALSE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        Long reviewId = latestPendingReview(productId);
        boolean already = false;
        if (reviewId == null) {
            if (pendingApproved(p)) {
                already = true;
            } else {
                throw new BusinessException(ErrorCode.CONFLICT, "没有待审核的内容修改，无需审核通过");
            }
        } else {
            reviews.decide(reviewId, "PASS", null, reviewerId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("alreadyApproved", already);
        out.put("detail", detail(productId));
        return out;
    }

    /** 上架 / 重新上架 / 发布已审内容修订：先按详情检查清单拦截并给出可读原因，再走统一发布校验。 */
    @Transactional
    Map<String, Object> publishNow(long productId, long operatorId) {
        Map<String, Object> d = detail(productId);
        String status = String.valueOf(d.get("status"));
        if ("ON_SALE".equals(status)) {
            if (!Boolean.TRUE.equals(d.get("canPublishRevision"))) {
                throw new BusinessException(ErrorCode.CONFLICT, "当前没有已审核通过、待发布的内容修改；仅修改图片/售价等资料无需发布");
            }
        } else if ("DRAFT".equals(status) || "OFF_SHELF".equals(status)) {
            List<?> issues = (List<?>) d.get("issues");
            if (issues != null && !issues.isEmpty()) {
                throw new BusinessException(ErrorCode.INVALID, "还不能上架：" + joinIssues(issues));
            }
        } else {
            throw new BusinessException(ErrorCode.CONFLICT, "商品当前状态不可上架");
        }
        Map<String, Object> result = publish.publish(productId);
        Map<String, Object> out = new LinkedHashMap<>(result);
        out.put("detail", detail(productId));
        return out;
    }

    /** 下架：在售 → 已下架（已生成订单/锁定库存不受影响，可稍后重新上架）。 */
    @Transactional
    Map<String, Object> takeOffShelf(long productId, long operatorId) {
        int n = db.update("UPDATE product SET status='OFF_SHELF', updated_at=NOW(3) WHERE id=? AND status='ON_SALE' AND deleted=FALSE",
            productId);
        if (n != 1) {
            Integer exists = db.queryForObject("SELECT COUNT(*) FROM product WHERE id=? AND deleted=FALSE", Integer.class, productId);
            if (exists == null || exists == 0) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
            throw new BusinessException(ErrorCode.CONFLICT, "只有在售商品可以下架");
        }
        events.publishEvent(new ProductChangedEvent(productId));
        return detail(productId);
    }

    // ---------- 图书库存盘点调整 ----------

    /** 图书 SKU 库存调整（补录/报损等）：库存不足 0 拦截，写盘点记录 + inventory_event 流水。 */
    @Transactional
    Map<String, Object> adjustStock(long productId, StockAdjustReq req, long operatorId) {
        if (req == null || req.skuId() == null || req.delta() == null) {
            throw new BusinessException(ErrorCode.INVALID, "skuId 与调整数量必填");
        }
        if (req.delta() == 0) throw new BusinessException(ErrorCode.INVALID, "调整数量不能为 0");
        if (Math.abs(req.delta()) > 9999) throw new BusinessException(ErrorCode.INVALID, "单次调整数量不能超过 9999");
        String reason = trimToNull(req.reason());
        if (reason == null) throw new BusinessException(ErrorCode.INVALID, "请填写调整原因（如：盘点补录、破损下架）");
        if (reason.length() > 200) throw new BusinessException(ErrorCode.INVALID, "调整原因不能超过 200 字");
        var prows = db.queryForList("SELECT product_type FROM product WHERE id=? AND deleted=FALSE", productId);
        if (prows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        if (!"BOOK".equals(String.valueOf(prows.get(0).get("product_type")))) {
            throw new BusinessException(ErrorCode.INVALID, "只有图书商品支持库存调整（服装为一物一码单品）");
        }
        var srows = db.queryForList("SELECT stock_qty FROM book_sku WHERE sku_id=? AND product_id=? FOR UPDATE",
            req.skuId(), productId);
        if (srows.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "SKU 不属于该商品");
        int before = num(srows.get(0).get("stock_qty")).intValue();
        int after = before + req.delta();
        if (after < 0) {
            throw new BusinessException(ErrorCode.INVALID,
                "调整后库存不能为负数（当前库存 " + before + " 件，本次调整 " + req.delta() + " 件）");
        }
        db.update("UPDATE book_sku SET stock_qty=? WHERE sku_id=?", after, req.skuId());
        KeyHolder key = new GeneratedKeyHolder();
        final int delta = req.delta();
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO stock_adjust_log(product_id,sku_id,delta,before_qty,after_qty,reason,operator_id)
                VALUES(?,?,?,?,?,?,?)
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, productId);
            ps.setLong(2, req.skuId());
            ps.setInt(3, delta);
            ps.setInt(4, before);
            ps.setInt(5, after);
            ps.setString(6, reason);
            ps.setLong(7, operatorId);
            return ps;
        }, key);
        long adjustId = Objects.requireNonNull(key.getKey()).longValue();
        db.update("""
            INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
            VALUES(?,?,'ADMIN_ADJUST',?,'ADJUST',?,0)
            """, productId, req.skuId(), adjustId, delta);
        events.publishEvent(new ProductChangedEvent(productId));
        return detail(productId);
    }

    // ---------- 分类维护 ----------

    /** 分类树：图书/服装两个大类（带类型与商品数）及各自子分类；商品数量按含所有状态（未删除）统计。 */
    List<Map<String, Object>> categories() {
        List<Map<String, Object>> rows = db.queryForList("""
            SELECT c.id,c.name,c.parent_id,c.product_type,p.product_type AS parent_type,
                   (SELECT COUNT(*) FROM product pr WHERE pr.category_id=c.id AND pr.deleted=FALSE) AS product_count
            FROM category c LEFT JOIN category p ON p.id=c.parent_id
            ORDER BY c.id
            """);
        Map<Long, Map<String, Object>> roots = new LinkedHashMap<>();
        for (var r : rows) {
            if (r.get("parent_id") == null) {
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("id", num(r.get("id")));
                node.put("name", r.get("name"));
                node.put("type", r.get("product_type"));
                node.put("productCount", r.get("product_count") == null ? 0L : num(r.get("product_count")).longValue());
                node.put("children", new ArrayList<Map<String, Object>>());
                roots.put(num(r.get("id")).longValue(), node);
            }
        }
        for (var r : rows) {
            if (r.get("parent_id") == null) continue;
            long parentId = num(r.get("parent_id")).longValue();
            Map<String, Object> root = roots.get(parentId);
            if (root == null) continue; // 只维护两级，历史更深层级不在此展示
            Map<String, Object> child = new LinkedHashMap<>();
            child.put("id", num(r.get("id")));
            child.put("name", r.get("name"));
            child.put("parentId", parentId);
            child.put("type", r.get("product_type") != null ? r.get("product_type") : r.get("parent_type"));
            child.put("productCount", r.get("product_count") == null ? 0L : num(r.get("product_count")).longValue());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> kids = (List<Map<String, Object>>) root.get("children");
            kids.add(child);
        }
        return new ArrayList<>(roots.values());
    }

    /** 新增子分类：只允许挂在图书/服装大类下（两级分类），自动生成分类编码。 */
    @Transactional
    List<Map<String, Object>> createCategory(CategoryReq req) {
        if (req == null || req.parentId() == null) throw new BusinessException(ErrorCode.INVALID, "请选择所属大类（图书/服装）");
        String name = trimToNull(req.name());
        if (name == null || name.length() > 32) throw new BusinessException(ErrorCode.INVALID, "分类名称需为 1～32 个字");
        var parents = db.queryForList("SELECT id,name,parent_id,product_type FROM category WHERE id=?", req.parentId());
        if (parents.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "所属大类不存在");
        if (parents.get(0).get("parent_id") != null) {
            throw new BusinessException(ErrorCode.INVALID, "只支持在图书/服装大类下新建子分类（最多两级）");
        }
        String type = trimToNull(parents.get(0).get("product_type"));
        if (type == null) throw new BusinessException(ErrorCode.CONFLICT, "该大类尚未标记商品类型（BOOK/CLOTHING），无法新建子分类");
        Integer dup = db.queryForObject("SELECT COUNT(*) FROM category WHERE parent_id=? AND name=?",
            Integer.class, req.parentId(), name);
        if (dup != null && dup > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "同一大类下已存在名为「" + name + "」的分类");
        }
        String code = "admin-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("INSERT INTO category(category_code,name,parent_id,product_type) VALUES(?,?,?,?)", code, name, req.parentId(), type);
        evictCategoryCache();
        return categories();
    }

    /** 重命名分类：同一大类下不可重名。 */
    @Transactional
    List<Map<String, Object>> renameCategory(long categoryId, CategoryReq req) {
        var rows = db.queryForList("SELECT id,name,parent_id FROM category WHERE id=?", categoryId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "分类不存在");
        String name = req == null ? null : trimToNull(req.name());
        if (name == null || name.length() > 32) throw new BusinessException(ErrorCode.INVALID, "分类名称需为 1～32 个字");
        Object parentId = rows.get(0).get("parent_id");
        if (parentId == null) throw new BusinessException(ErrorCode.CONFLICT, "图书/服装大类名称不可修改");
        Integer dup = db.queryForObject("SELECT COUNT(*) FROM category WHERE parent_id=? AND name=? AND id<>?",
            Integer.class, parentId, name, categoryId);
        if (dup != null && dup > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "同一大类下已存在名为「" + name + "」的分类");
        }
        db.update("UPDATE category SET name=? WHERE id=?", name, categoryId);
        evictCategoryCache();
        return categories();
    }

    /** 删除子分类：根分类不可删；仍有子分类、商品或价格规则引用时拒绝。 */
    @Transactional
    List<Map<String, Object>> deleteCategory(long categoryId) {
        var rows = db.queryForList("SELECT id,name,parent_id FROM category WHERE id=?", categoryId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "分类不存在");
        if (rows.get(0).get("parent_id") == null) throw new BusinessException(ErrorCode.CONFLICT, "图书/服装大类不能删除");
        Integer child = db.queryForObject("SELECT COUNT(*) FROM category WHERE parent_id=?", Integer.class, categoryId);
        if (child != null && child > 0) throw new BusinessException(ErrorCode.CONFLICT, "该分类下还有子分类，不能删除");
        Long prod = db.queryForObject("SELECT COUNT(*) FROM product WHERE category_id=? AND deleted=FALSE", Long.class, categoryId);
        if (prod != null && prod > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "该分类下还有 " + prod + " 个商品，请先把商品调整到其他分类");
        }
        try {
            db.update("DELETE FROM category WHERE id=?", categoryId);
        } catch (DataAccessException e) {
            throw new BusinessException(ErrorCode.CONFLICT, "该分类仍被回收价格规则等数据引用，不能删除");
        }
        evictCategoryCache();
        return categories();
    }

    private void evictCategoryCache() {
        if (cache != null) cache.evict("categories");
    }

    // ---------- 内部校验与辅助 ----------

    /**
     * 上架前检查清单：所有不能上架的原因都以中文逐条列出（供详情展示与上架接口拦截），
     * 真正的强校验仍以 PublishService.publish 为准。
     */
    private List<String> compileIssues(Map<String, Object> p, Map<String, Object> book,
                                       Map<String, Object> clothing, List<Map<String, Object>> skus) {
        String type = String.valueOf(p.get("product_type"));
        String status = String.valueOf(p.get("status"));
        boolean hasPending = p.get("pending_hash") != null;
        int contentVersion = p.get("content_version") == null ? 0 : num(p.get("content_version")).intValue();
        boolean approved = pendingApproved(p);
        List<String> issues = new ArrayList<>();
        if (!"CONFIRMED".equals(String.valueOf(p.get("inbound_status")))) {
            issues.add("来源尚未入库确认（请先在「内容审核」页完成入库确认后再上架）");
        }

        String title = hasPending && p.get("pending_title") != null
            ? String.valueOf(p.get("pending_title")) : String.valueOf(p.get("title"));
        String desc = hasPending && p.get("pending_desc") != null
            ? String.valueOf(p.get("pending_desc"))
            : (p.get("description") == null ? "" : String.valueOf(p.get("description")));
        if (title == null || title.isBlank()) issues.add("请填写商品标题");
        else if (title.trim().length() > 30) issues.add("商品标题不能超过 30 字（当前 " + title.trim().length() + " 字）");
        if (p.get("main_image") == null || String.valueOf(p.get("main_image")).isBlank()) {
            issues.add("请上传商品主图");
        }
        BigDecimal salePrice = p.get("sale_price") == null ? null : new BigDecimal(String.valueOf(p.get("sale_price")));
        if (salePrice == null || salePrice.signum() <= 0) issues.add("商品售价必须大于 0");
        boolean needStock = !"ON_SALE".equals(status);

        if ("BOOK".equals(type)) {
            String isbn = book == null || book.get("isbn") == null ? null : String.valueOf(book.get("isbn"));
            if (isbn == null || isbn.isBlank()) issues.add("缺少 ISBN 关联，无法上架");
            if (needStock) {
                if (skus.isEmpty()) {
                    issues.add("缺少图书 SKU（品相/售价/库存）");
                } else {
                    boolean badGrade = false, badPrice = false;
                    int total = 0;
                    for (var s : skus) {
                        if (!GRADES.contains(String.valueOf(s.get("grade")))) badGrade = true;
                        BigDecimal price = s.get("salePrice") == null ? null : new BigDecimal(String.valueOf(s.get("salePrice")));
                        if (price == null || price.signum() <= 0) badPrice = true;
                        total += num(s.get("stockQty")).intValue();
                    }
                    if (badGrade) issues.add("存在品相非法的图书 SKU");
                    if (badPrice) issues.add("存在售价为 0 的图书 SKU，请填写售价");
                    if (total <= 0) issues.add("图书可售库存为 0，请先调整库存");
                }
            }
        } else {
            if (clothing == null) {
                issues.add("缺少服装单品信息");
            } else {
                String grade = trimToNull(clothing.get("grade"));
                if (grade == null || !GRADES.contains(grade)) issues.add("请选择服装品相");
                String material = trimToNull(clothing.get("material"));
                if (material == null) material = pendingMaterial(p);
                if (material == null) issues.add("请填写服装材质（发布前需核实材质）");
                if (trimToNull(clothing.get("flawDesc")) == null) issues.add("请填写瑕疵披露（无瑕疵请填“无明显瑕疵”）");
                if (needStock) {
                    String cs = String.valueOf(clothing.get("status"));
                    if ("LOCKED".equals(cs)) issues.add("服装单品已被订单锁定，暂不能上架");
                    else if ("SOLD".equals(cs)) issues.add("服装单品已售出，不能上架");
                    else if (!"IN_STOCK".equals(cs)) issues.add("服装单品尚未入库，不能上架");
                }
            }
        }

        // 内容审核状态（与 PublishService 的前置条件一致）。
        if ("DRAFT".equals(status)) {
            if (contentVersion > 0 && !approved) {
                issues.add("请先点击「审核通过」完成内容审核后再上架");
            } else if (contentVersion == 0 && (desc.isBlank() || desc.trim().length() < 150 || desc.trim().length() > 250)) {
                issues.add("请填写商品描述（150～250 字）");
            }
        } else if ("OFF_SHELF".equals(status)) {
            if (hasPending && !approved) issues.add("内容修改待审核，请先通过审核再重新上架");
        } else if ("ON_SALE".equals(status)) {
            if (hasPending && !approved) issues.add("内容修改待审核，通过后才能发布更新");
        }
        return issues;
    }

    private boolean pendingApproved(Map<String, Object> p) {
        if (p.get("pending_hash") == null) return false;
        Integer approvedVersion = p.get("approved_content_version") == null ? null
            : num(p.get("approved_content_version")).intValue();
        int contentVersion = p.get("content_version") == null ? 0 : num(p.get("content_version")).intValue();
        String approvedHash = p.get("approved_hash") == null ? null : String.valueOf(p.get("approved_hash"));
        String pendingHash = String.valueOf(p.get("pending_hash"));
        return approvedVersion != null && approvedVersion == contentVersion
            && approvedHash != null && approvedHash.equals(pendingHash);
    }

    private Long latestPendingReview(long productId) {
        var rows = db.queryForList("""
            SELECT id FROM ai_review_task
            WHERE product_id=? AND review_type IN ('CONTENT','MANUAL') AND invalidated=FALSE AND result IS NULL
            ORDER BY id DESC LIMIT 1
            """, productId);
        return rows.isEmpty() ? null : num(rows.get(0).get("id")).longValue();
    }

    /** 已审属性快照里的材质（AI 补全属性时材质可能只落在待审快照，发布时会一并写入正式单品）。 */
    private String pendingMaterial(Map<String, Object> p) {
        JsonNode root = Json.read(p.get("pending_attrs") == null ? null : String.valueOf(p.get("pending_attrs")));
        if (root == null || !root.isObject()) return null;
        JsonNode attrs = root.get("attrs");
        if (attrs == null || !attrs.isObject()) return null;
        JsonNode m = attrs.get("material");
        if (m == null || m.isNull()) return null;
        String s = m.asText("").trim();
        return s.isEmpty() ? null : s;
    }

    private String firstString(String sql, Object... args) {
        var rows = db.queryForList(sql, args);
        if (rows.isEmpty()) return null;
        Object v = rows.get(0).values().iterator().next();
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private BigDecimal validPrice(BigDecimal value, String label) {
        if (value == null) throw new BusinessException(ErrorCode.INVALID, label + "不能为空");
        if (value.signum() <= 0) throw new BusinessException(ErrorCode.INVALID, label + "必须大于 0");
        if (value.compareTo(MAX_PRICE) > 0) throw new BusinessException(ErrorCode.INVALID, label + "不能超过 999999.99");
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static String limit(String value, int max, String label) {
        if (value != null && value.length() > max) {
            throw new BusinessException(ErrorCode.INVALID, label + "不能超过 " + max + " 字");
        }
        return value;
    }

    private static String trimToNull(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String joinIssues(List<?> issues) {
        List<String> parts = new ArrayList<>();
        for (Object i : issues) parts.add(String.valueOf(i));
        return String.join("；", parts);
    }

    private static Number num(Object v) { return (Number) v; }

    private static String time(Object v) { return v == null ? null : String.valueOf(v); }
}
