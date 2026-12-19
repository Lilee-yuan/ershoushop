package cn.shiguang.ai;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.ProductChangedEvent;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 阶段九 · 审核后显式发布（上架）服务。
 *
 * 发布事务校验：来源已结算或手工入库已确认（inbound_status=CONFIRMED）、价格 > 0、品相、可售库存/瑕疵披露/材质，
 * 以及「AI 建议只有当前内容版本 PASS 或 MODIFY 后才可发布」——
 *   审批必须绑定 product.content_version 与 pending_hash（当前版本 + 当前摘要），旧版审核/重新生成/再次编辑均失效；
 *   未核实的赠品、奖项、版本、笔记签名、材质主张一律不得发布。
 *
 * 不重复入库：
 *   - 库存只由入库确认（手工入库）或回收结算写入，入库确认以 inventory_event UNIQUE(source_type,source_line_id,action) 幂等；
 *   - 发布本身只切状态与覆盖正式字段，不修改库存；重复发布返回业务冲突；
 *   - 已上架商品的纯文案修订只覆盖标题/描述/属性，不触发入库。
 */
@Service
class PublishService {
    private static final Logger log = LoggerFactory.getLogger(PublishService.class);
    private static final List<String> CLOTHING_APPLY_KEYS = List.of("kind", "brand", "color", "material", "size");

    private final JdbcTemplate db;
    private final ContentValidator validator;
    private final ContentFactsService factsService;
    private final ApplicationEventPublisher events;
    private final PricingOrderService pricing;

    PublishService(JdbcTemplate db, ContentValidator validator, ContentFactsService factsService,
                   ApplicationEventPublisher events, PricingOrderService pricing) {
        this.db = db;
        this.validator = validator;
        this.factsService = factsService;
        this.events = events;
        this.pricing = pricing;
    }

    // ---------- 入库确认（手工入库已确认） ----------

    @Transactional
    Map<String, Object> inboundConfirm(long productId, Long skuId, Integer quantity) {
        var rows = db.queryForList("""
            SELECT id,product_type,status,inbound_status FROM product WHERE id=? AND deleted=FALSE FOR UPDATE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        if ("CONFIRMED".equals(String.valueOf(p.get("inbound_status")))) {
            throw new BusinessException(ErrorCode.CONFLICT, "该商品已入库确认，不可重复入库");
        }
        String type = String.valueOf(p.get("product_type"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("productType", type);
        if ("BOOK".equals(type)) {
            if (skuId == null || quantity == null || quantity < 1 || quantity > 9999) {
                throw new BusinessException(ErrorCode.INVALID, "图书入库确认需指定 skuId 与 1~9999 的 quantity");
            }
            var sku = db.queryForList("SELECT sku_id,grade,stock_qty FROM book_sku WHERE sku_id=? AND product_id=?", skuId, productId);
            if (sku.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "SKU 不属于该商品");
            try {
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,?,'PUBLISH_INBOUND',?,'RECEIVE',?,0)
                    """, productId, skuId, productId, quantity);
            } catch (DuplicateKeyException dup) {
                throw new BusinessException(ErrorCode.CONFLICT, "该商品入库已登记，不可重复入库");
            }
            db.update("UPDATE book_sku SET stock_qty=stock_qty+? WHERE sku_id=?", quantity, skuId);
            out.put("skuId", String.valueOf(skuId));
            out.put("stockAdded", quantity);
            out.put("stockQty", db.queryForObject("SELECT stock_qty FROM book_sku WHERE sku_id=?", Integer.class, skuId));
        } else {
            var ci = db.queryForList("SELECT status FROM clothing_item WHERE product_id=? FOR UPDATE", productId);
            if (ci.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "服装单品明细不存在");
            String cs = String.valueOf(ci.get(0).get("status"));
            if (!"PENDING".equals(cs)) throw new BusinessException(ErrorCode.CONFLICT, "服装单品当前状态 " + cs + "，不能入库确认");
            try {
                db.update("""
                    INSERT INTO inventory_event(product_id,sku_id,source_type,source_line_id,action,available_delta,locked_delta)
                    VALUES(?,NULL,'PUBLISH_INBOUND',?,'RECEIVE',1,0)
                    """, productId, productId);
            } catch (DuplicateKeyException dup) {
                throw new BusinessException(ErrorCode.CONFLICT, "该商品入库已登记，不可重复入库");
            }
            db.update("UPDATE clothing_item SET status='IN_STOCK' WHERE product_id=? AND status='PENDING'", productId);
            out.put("clothingStatus", "IN_STOCK");
            out.put("stockAdded", 1);
            // 一物一品服装入库一次性出价（参考同类历史成交区间 + 品相系数，只生成一次，失败不影响入库确认）。
            try {
                Map<String, Object> priced = pricing.priceNewClothing(productId);
                out.put("initialPricing", priced);
            } catch (Exception e) {
                log.warn("服装入库一次性出价生成失败（不影响入库确认）：product={} err={}", productId, e.getMessage());
            }
        }
        db.update("UPDATE product SET inbound_status='CONFIRMED', inbound_confirmed_at=NOW(3) WHERE id=?", productId);
        out.put("inboundStatus", "CONFIRMED");
        return out;
    }

    // ---------- 显式发布 ----------

    @Transactional
    @SuppressWarnings("unchecked")
    Map<String, Object> publish(long productId) {
        var rows = db.queryForList("""
            SELECT id,product_type,title,sub_title,description,sale_price,category_id,status,source,
                   pending_title,pending_desc,pending_attrs,pending_hash,content_version,
                   approved_content_version,approved_hash,published_content_version,inbound_status
            FROM product WHERE id=? AND deleted=FALSE FOR UPDATE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        String status = String.valueOf(p.get("status"));
        if (!"DRAFT".equals(status) && !"ON_SALE".equals(status) && !"OFF_SHELF".equals(status)) {
            throw new BusinessException(ErrorCode.CONFLICT, "商品当前状态 " + status + " 不可发布");
        }
        boolean relist = "OFF_SHELF".equals(status);
        String type = String.valueOf(p.get("product_type"));
        boolean hasPending = p.get("pending_hash") != null;
        String pendingHash = p.get("pending_hash") == null ? null : String.valueOf(p.get("pending_hash"));
        int contentVersion = ((Number) p.get("content_version")).intValue();
        Integer approvedVersion = p.get("approved_content_version") == null ? null : ((Number) p.get("approved_content_version")).intValue();
        String approvedHash = p.get("approved_hash") == null ? null : String.valueOf(p.get("approved_hash"));
        Integer publishedVersion = p.get("published_content_version") == null ? null : ((Number) p.get("published_content_version")).intValue();

        boolean contentApproved = hasPending && approvedVersion != null && approvedVersion == contentVersion
                && approvedHash != null && approvedHash.equals(pendingHash);
        if (hasPending && !contentApproved) {
            throw new BusinessException(ErrorCode.INVALID,
                    "当前内容版本 v" + contentVersion + " 尚未通过审核或批准已失效，不得发布");
        }

        if ("ON_SALE".equals(status)) {
            // 已上架：只允许发布新的已审内容版本（纯文案修改，不触发入库、不改库存）。
            if (!hasPending || (publishedVersion != null && publishedVersion >= contentVersion)) {
                throw new BusinessException(ErrorCode.CONFLICT, "商品已上架，无新的已审内容可发布（重复发布不会重复入库）");
            }
            verifyClaims(type, productId, p, hasPending);
            applyContent(p, type, productId);
            db.update("""
                UPDATE product SET pending_title=NULL, pending_desc=NULL, pending_attrs=NULL, pending_hash=NULL,
                       published_content_version=? WHERE id=?
                """, contentVersion, productId);
            evictCache(productId);
            return result(productId, "CONTENT_REVISED", contentVersion);
        }

        // DRAFT → ON_SALE 首次上架；OFF_SHELF → ON_SALE 重新上架（曾上架商品：无待审修订直接重新上架，
        // 有待审修订则必须已批准，发布时一并应用）。
        // 0) 首次上架：经 AI 内容生成/人工编辑的商品（content_version>0）必须存在绑定当前版本与摘要的有效批准。
        //    驳回（清空 pending 与批准）、旧版审核、重新生成未审均不满足，直接拦截。
        //    重新上架：下架前已发布的老版本不再要求重新审核（仅校验正式字段/库存/品相），但有未批准的待审修订时拦截。
        if (!relist && contentVersion > 0 && !contentApproved) {
            throw new BusinessException(ErrorCode.INVALID,
                    "当前内容版本 v" + contentVersion + " 尚未通过审核或批准已失效（驳回/修改后需重新提交审核），不得发布");
        }
        // 1) 来源已结算（回收）或手工入库已确认（inbound_status=CONFIRMED）。
        if (!"CONFIRMED".equals(String.valueOf(p.get("inbound_status")))) {
            throw new BusinessException(ErrorCode.INVALID, "来源尚未入库确认（回收结算或手工入库确认后方可发布）");
        }
        // 2) 价格。
        BigDecimal price = ContentFactsService.decimal(p.get("sale_price"));
        if (price == null || price.signum() <= 0) throw new BusinessException(ErrorCode.INVALID, "售价必须大于 0");
        String title = hasPending && p.get("pending_title") != null
                ? String.valueOf(p.get("pending_title")) : String.valueOf(p.get("title"));
        if (title == null || title.isBlank()) throw new BusinessException(ErrorCode.INVALID, "标题不能为空");

        // 3) 品相 / 库存 / 瑕疵 / 材质。
        if ("BOOK".equals(type)) {
            Integer skuCount = db.queryForObject("""
                SELECT COUNT(*) FROM book_sku WHERE product_id=? AND grade IN ('NEW','LIKE_NEW','GOOD','ACCEPTABLE')
                """, Integer.class, productId);
            if (skuCount == null || skuCount == 0) throw new BusinessException(ErrorCode.INVALID, "图书缺少有效品相 SKU，不得发布");
            Integer stock = db.queryForObject("SELECT COALESCE(SUM(stock_qty),0) FROM book_sku WHERE product_id=?", Integer.class, productId);
            if (stock == null || stock <= 0) throw new BusinessException(ErrorCode.INVALID, "图书无可售库存，不得发布");
            Integer bp = db.queryForObject("SELECT COUNT(*) FROM book_product WHERE product_id=?", Integer.class, productId);
            if (bp == null || bp == 0) throw new BusinessException(ErrorCode.INVALID, "图书缺少 ISBN 关联，不得发布");
        } else {
            var ci = db.queryForList("""
                SELECT kind,brand,color,material,size,grade,flaw_desc,status FROM clothing_item WHERE product_id=? FOR UPDATE
                """, productId);
            if (ci.isEmpty()) throw new BusinessException(ErrorCode.INVALID, "服装单品明细不存在，不得发布");
            var c = ci.get(0);
            if (c.get("grade") == null || String.valueOf(c.get("grade")).isBlank()) {
                throw new BusinessException(ErrorCode.INVALID, "服装品相未填写，不得发布");
            }
            if (c.get("flaw_desc") == null || String.valueOf(c.get("flaw_desc")).isBlank()) {
                throw new BusinessException(ErrorCode.INVALID, "服装瑕疵未披露，不得发布");
            }
            String material = effectiveMaterial(type, productId, p, hasPending);
            if (material == null || material.isBlank()) {
                throw new BusinessException(ErrorCode.INVALID, "服装材质未核实，不得发布");
            }
            String cs = String.valueOf(c.get("status"));
            if ("PENDING".equals(cs)) throw new BusinessException(ErrorCode.INVALID, "服装单品尚未入库确认，不得发布");
            if (!"IN_STOCK".equals(cs)) throw new BusinessException(ErrorCode.INVALID, "服装单品当前状态 " + cs + "，不可发布");
        }

        // 4) 未核实主张拦截：赠品、奖项、版本、笔记签名、材质。
        verifyClaims(type, productId, p, hasPending);

        // 5) 覆盖正式字段（仅已批准内容）并上架；库存不动。
        if (hasPending) applyContent(p, type, productId);
        db.update("""
            UPDATE product SET status='ON_SALE', published_at=NOW(3),
                   published_content_version=CASE WHEN ? THEN content_version ELSE published_content_version END,
                   pending_title=NULL, pending_desc=NULL, pending_attrs=NULL, pending_hash=NULL
            WHERE id=?
            """, hasPending, productId);
        evictCache(productId);
        return result(productId, relist ? "RESHELVED" : "PUBLISHED", contentVersion);
    }

    /** 发布前的主张核实：标题 + 描述 + 材质（服装最终材质 = 已批准属性里的材质，否则正式材质）。 */
    @SuppressWarnings("unchecked")
    private void verifyClaims(String type, long productId, Map<String, Object> p, boolean hasPending) {
        String title = hasPending && p.get("pending_title") != null
                ? String.valueOf(p.get("pending_title")) : String.valueOf(p.get("title"));
        String desc = hasPending && p.get("pending_desc") != null ? String.valueOf(p.get("pending_desc"))
                : (p.get("description") == null ? null : String.valueOf(p.get("description")));
        String material = "CLOTHING".equals(type) ? effectiveMaterial(type, productId, p, hasPending) : null;
        Map<String, Object> facts = factsService.build(productId);
        String verified = facts.get("verifiedText") == null ? null : String.valueOf(facts.get("verifiedText"));
        List<Map<String, String>> unverified = validator.unverifiedClaims(type, title, desc, material, verified);
        if (!unverified.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID, "存在未核实信息，不得发布：" + describe(unverified));
        }
    }

    /** 服装最终材质：已批准属性中的材质优先，其次正式单品材质。 */
    @SuppressWarnings("unchecked")
    private String effectiveMaterial(String type, long productId, Map<String, Object> p, boolean hasPending) {
        if (!"CLOTHING".equals(type)) return null;
        if (hasPending) {
            Map<String, Object> snap = parseMap(p.get("pending_attrs"));
            if (snap.get("attrs") instanceof Map<?, ?> m) {
                Object mv = m.get("material");
                if (mv != null && !String.valueOf(mv).isBlank()) return String.valueOf(mv).trim();
            }
        }
        var ci = db.queryForList("SELECT material FROM clothing_item WHERE product_id=? LIMIT 1", productId);
        if (!ci.isEmpty() && ci.get(0).get("material") != null) {
            String m = String.valueOf(ci.get(0).get("material")).trim();
            return m.isEmpty() ? null : m;
        }
        return null;
    }

    /** 把已批准的待审内容覆盖到正式字段（标题/描述/服装属性）。 */
    @SuppressWarnings("unchecked")
    private void applyContent(Map<String, Object> p, String type, long productId) {
        if (p.get("pending_title") != null) {
            db.update("UPDATE product SET title=? WHERE id=?", String.valueOf(p.get("pending_title")), productId);
        }
        if (p.get("pending_desc") != null) {
            db.update("UPDATE product SET description=? WHERE id=?", String.valueOf(p.get("pending_desc")), productId);
        }
        if ("CLOTHING".equals(type)) {
            Map<String, Object> snap = parseMap(p.get("pending_attrs"));
            Map<String, Object> attrs = snap.get("attrs") instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : Map.of();
            List<String> sets = new ArrayList<>();
            List<Object> args = new ArrayList<>();
            for (String key : CLOTHING_APPLY_KEYS) {
                Object v = attrs.get(key);
                if (v == null || String.valueOf(v).isBlank()) continue;
                sets.add(key + "=?");
                args.add(String.valueOf(v).trim());
            }
            if (!sets.isEmpty()) {
                args.add(productId);
                db.update("UPDATE clothing_item SET " + String.join(",", sets) + " WHERE product_id=?", args.toArray());
            }
        }
    }

    private Map<String, Object> result(long productId, String action, int contentVersion) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("action", action);
        out.put("contentVersion", contentVersion);
        out.put("detail", status(productId));
        return out;
    }

    /** 发布相关状态查询：商品状态、入库确认、库存/单品状态、内容版本与待审情况。 */
    Map<String, Object> status(long productId) {
        var rows = db.queryForList("""
            SELECT id,product_code,product_type,title,description,status,sale_price,published_at,
                   pending_title,pending_desc,pending_hash,content_version,approved_content_version,approved_hash,
                   published_content_version,inbound_status,inbound_confirmed_at
            FROM product WHERE id=? AND deleted=FALSE
            """, productId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING, "商品不存在");
        var p = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", String.valueOf(productId));
        out.put("productCode", p.get("product_code"));
        out.put("productType", p.get("product_type"));
        out.put("title", p.get("title"));
        out.put("description", p.get("description"));
        out.put("status", p.get("status"));
        out.put("salePrice", p.get("sale_price"));
        out.put("publishedAt", p.get("published_at") == null ? null : String.valueOf(p.get("published_at")));
        out.put("inboundStatus", p.get("inbound_status"));
        out.put("inboundConfirmedAt", p.get("inbound_confirmed_at") == null ? null : String.valueOf(p.get("inbound_confirmed_at")));
        out.put("contentVersion", p.get("content_version"));
        out.put("pendingTitle", p.get("pending_title"));
        out.put("pendingDescription", p.get("pending_desc"));
        out.put("pendingHash", p.get("pending_hash"));
        out.put("approvedContentVersion", p.get("approved_content_version"));
        out.put("approvedHash", p.get("approved_hash"));
        out.put("publishedContentVersion", p.get("published_content_version"));
        boolean approved = p.get("pending_hash") != null && p.get("approved_content_version") != null
                && ((Number) p.get("approved_content_version")).intValue() == ((Number) p.get("content_version")).intValue()
                && String.valueOf(p.get("pending_hash")).equals(String.valueOf(p.get("approved_hash")));
        out.put("contentApproved", approved);
        if ("BOOK".equals(String.valueOf(p.get("product_type")))) {
            out.put("skus", db.queryForList("""
                SELECT sku_id,isbn,grade,sale_price,stock_qty,locked_qty FROM book_sku WHERE product_id=? ORDER BY sku_id
                """, productId).stream().map(r -> {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("skuId", String.valueOf(r.get("sku_id")));
                s.put("isbn", r.get("isbn"));
                s.put("grade", r.get("grade"));
                s.put("salePrice", r.get("sale_price"));
                s.put("stockQty", r.get("stock_qty"));
                s.put("lockedQty", r.get("locked_qty"));
                return s;
            }).toList());
        } else {
            var ci = db.queryForList("""
                SELECT item_code,kind,brand,color,material,size,grade,flaw_desc,status FROM clothing_item WHERE product_id=? LIMIT 1
                """, productId);
            if (!ci.isEmpty()) {
                var c = ci.get(0);
                Map<String, Object> clothing = new LinkedHashMap<>();
                clothing.put("itemCode", c.get("item_code"));
                clothing.put("kind", c.get("kind"));
                clothing.put("brand", c.get("brand"));
                clothing.put("color", c.get("color"));
                clothing.put("material", c.get("material"));
                clothing.put("size", c.get("size"));
                clothing.put("grade", c.get("grade"));
                clothing.put("flawDesc", c.get("flaw_desc"));
                clothing.put("status", c.get("status"));
                out.put("clothing", clothing);
            }
        }
        return out;
    }

    /** 发布成功后由 CacheInvalidator 在事务提交后失效详情/列表/首页/热销缓存（失败持久化并重试）。 */
    private void evictCache(long productId) {
        events.publishEvent(new ProductChangedEvent(productId));
        log.info("商品发布事件已登记：productId={}", productId);
    }

    private static String describe(List<Map<String, String>> claims) {
        List<String> parts = new ArrayList<>();
        for (var c : claims) parts.add(ContentReviewService.label(c.get("type")) + "「" + c.get("text") + "」");
        return String.join("、", parts);
    }

    private static Map<String, Object> parseMap(Object raw) {
        if (raw == null) return new LinkedHashMap<>();
        JsonNode n = Json.read(String.valueOf(raw));
        if (n == null || !n.isObject()) return new LinkedHashMap<>();
        return Json.mapper.convertValue(n, Map.class);
    }
}
