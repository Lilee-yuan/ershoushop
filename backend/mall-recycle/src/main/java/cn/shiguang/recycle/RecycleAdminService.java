package cn.shiguang.recycle;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理端质检定价 + 结算 + 回收入库联动。
 *
 * 状态机：SUBMITTED → COLLECTED → QUALITY_CHECKING → PRICED → USER_CONFIRMED → SETTLED。
 * 约束：状态流转禁止跳跃；余额变动双写审计；同 ISBN 二次回收累加库存。
 */
@Service
class RecycleAdminService {
    private final JdbcTemplate db;
    private final BalanceService balanceService;
    private final RecycleService recycleService;

    @Autowired
    RecycleAdminService(JdbcTemplate db, BalanceService balanceService, RecycleService recycleService) {
        this.db = db;
        this.balanceService = balanceService;
        this.recycleService = recycleService;
    }

    /** 兼容单测/旧装配：仅人工质检路径可不注入报价服务。 */
    RecycleAdminService(JdbcTemplate db, BalanceService balanceService) {
        this(db, balanceService, null);
    }

    // ---------- 工作台：订单列表 / 详情 ----------

    /** 状态分组筛选：前端工作台按 tab 查询，未知值按全部返回。 */
    private static final Map<String, List<String>> STATUS_GROUPS = Map.of(
        "PENDING_QC", List.of("SUBMITTED", "COLLECTED", "QUALITY_CHECKING"),
        "PRICED", List.of("PRICED"),
        "USER_CONFIRMED", List.of("USER_CONFIRMED"),
        "SETTLED", List.of("SETTLED"),
        "USER_REJECTED", List.of("USER_REJECTED")
    );

    List<Map<String, Object>> listOrders(String statusGroup) {
        List<String> statuses = statusGroup == null ? null : STATUS_GROUPS.get(statusGroup);
        StringBuilder sql = new StringBuilder("""
            SELECT o.id,o.order_no,o.member_id,o.channel,o.status,o.created_at,
                   (SELECT COUNT(*) FROM recycle_item i WHERE i.recycle_order_id=o.id) AS item_count,
                   (SELECT COALESCE(SUM(i.estimate_price),0) FROM recycle_item i WHERE i.recycle_order_id=o.id) AS estimate_total,
                   (SELECT COALESCE(SUM(CASE WHEN i.inspection_result='FAIL' THEN 0 ELSE COALESCE(i.deal_price,0) END),0)
                      FROM recycle_item i WHERE i.recycle_order_id=o.id) AS deal_total
            FROM recycle_order o
            """);
        List<Object> args = new ArrayList<>();
        if (statuses != null && !statuses.isEmpty()) {
            sql.append(" WHERE o.status IN (").append(String.join(",", java.util.Collections.nCopies(statuses.size(), "?"))).append(")");
            args.addAll(statuses);
        }
        sql.append(" ORDER BY o.id DESC LIMIT 200");
        return Json.camelRows(db.queryForList(sql.toString(), args.toArray()));
    }

    Map<String, Object> orderDetail(long orderId) {
        var orders = db.queryForList("""
            SELECT o.id,o.order_no,o.member_id,o.channel,o.status,o.created_at,o.quote_version
            FROM recycle_order o WHERE o.id=?
            """, orderId);
        if (orders.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Map<String, Object> out = new LinkedHashMap<>(Json.camel(orders.get(0)));
        out.put("items", Json.camelRows(db.queryForList("""
            SELECT id,item_type,isbn,title,author,category_name,brand,clothing_desc,images,
                   self_grade,self_condition,self_condition_score,actual_grade,qc_condition,qc_condition_score,
                   grade,estimate_price,deal_price,inspection_result,flaw_desc,
                   product_id,sku_id,priced_at
            FROM recycle_item WHERE recycle_order_id=? ORDER BY id
            """, orderId)));
        return out;
    }

    // ---------- 待质检列表 ----------

    List<Map<String, Object>> pendingList() {
        return Json.camelRows(db.queryForList("""
            SELECT o.id,o.order_no,o.channel,o.status,o.created_at
            FROM recycle_order o
            WHERE o.status IN ('SUBMITTED','COLLECTED','QUALITY_CHECKING')
            ORDER BY o.id DESC
            """));
    }

    // ---------- 逐条质检 ----------

    record InspectReq(String actualGrade, BigDecimal dealPrice, String inspectionResult, String flawDesc,
                      Map<String, String> condition) {
        InspectReq(String actualGrade, BigDecimal dealPrice, String inspectionResult, String flawDesc) {
            this(actualGrade, dealPrice, inspectionResult, flawDesc, null);
        }
    }

    @Transactional
    Map<String, Object> inspect(long orderId, long itemId, InspectReq req) {
        // 校验回收单状态，进入质检态。
        var order = db.queryForList("SELECT status FROM recycle_order WHERE id=?", orderId);
        if (order.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        var rows = db.queryForList(
            "SELECT item_type,isbn,category_name FROM recycle_item WHERE id=? AND recycle_order_id=?", itemId, orderId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        String status = String.valueOf(order.get(0).get("status"));
        if (!("SUBMITTED".equals(status) || "COLLECTED".equals(status) || "QUALITY_CHECKING".equals(status)))
            throw new BusinessException(ErrorCode.CONFLICT);

        // 进入质检态（幂等）。
        db.update("UPDATE recycle_order SET status='QUALITY_CHECKING' WHERE id=? AND status IN ('SUBMITTED','COLLECTED')",
            orderId);

        String result = req.inspectionResult() == null ? "PASS" : req.inspectionResult();
        // 质检结果只允许 PASS/FAIL：防止自由文本进入 settle 后被静默跳过，造成账实分离。
        if (!"PASS".equals(result) && !"FAIL".equals(result))
            throw new BusinessException(ErrorCode.INVALID);
        if (req.dealPrice() != null && req.dealPrice().signum() < 0)
            throw new BusinessException(ErrorCode.INVALID);
        String flaw = req.flawDesc() == null ? null : req.flawDesc().trim();
        if (flaw != null && flaw.isEmpty()) flaw = null;
        if (flaw != null && flaw.length() > 500) throw new BusinessException(ErrorCode.INVALID);

        String itemType = String.valueOf(rows.get(0).get("item_type"));
        String isbn = rows.get(0).get("isbn") == null ? null : String.valueOf(rows.get(0).get("isbn"));
        String categoryName = rows.get(0).get("category_name") == null ? null
            : String.valueOf(rows.get(0).get("category_name"));
        String actualGrade = req.actualGrade();
        BigDecimal dealPrice = req.dealPrice();
        String qcCondition = null;
        Integer qcScore = null;

        if ("BOOK".equals(itemType) && req.condition() != null) {
            // 图书：与用户自查同一份清单、同一套评分与定价规则，质检员只勾选实物情况，系统定品相与成交价。
            BookConditionRubric.Result condition = BookConditionRubric.evaluate(req.condition());
            if (!condition.valid() && !condition.complete())
                throw new BusinessException(ErrorCode.INVALID, condition.error());
            qcCondition = Json.mapper.valueToTree(condition.answers()).toString();
            qcScore = condition.score();
            actualGrade = condition.grade();
            if (!condition.accepted() || "FAIL".equals(result)) {
                // 命中不回收项或质检员选择不通过：成交价留空，不参与结算与入库。
                result = "FAIL";
                dealPrice = null;
            } else {
                if (recycleService == null) throw new BusinessException(ErrorCode.INTERNAL);
                Map<String, Object> quote = recycleService.quoteBook(isbn, actualGrade, condition);
                dealPrice = (BigDecimal) quote.get("estimatePrice");
            }
        } else if ("CLOTHING".equals(itemType) && req.condition() != null) {
            // 服装：与用户自查同一份清单，质检员逐项核对实物，系统自动定品相与成交价（忽略前端手填价格）。
            ClothingConditionRubric.Result condition = ClothingConditionRubric.evaluate(req.condition());
            if (!condition.valid() && !condition.complete())
                throw new BusinessException(ErrorCode.INVALID, condition.error());
            qcCondition = Json.mapper.valueToTree(condition.answers()).toString();
            qcScore = condition.score();
            actualGrade = condition.grade();
            if (!condition.accepted() || "FAIL".equals(result)) {
                result = "FAIL";
                dealPrice = null;
            } else {
                if (recycleService == null) throw new BusinessException(ErrorCode.INTERNAL);
                Map<String, Object> quote = recycleService.quoteClothing(categoryName, actualGrade, condition);
                dealPrice = (BigDecimal) quote.get("estimatePrice");
            }
        } else if ("PASS".equals(result) && dealPrice == null) {
            // 历史数据（未提交清单）：沿用人工质检，通过必须给出成交价（允许 0 元象征价）。
            throw new BusinessException(ErrorCode.INVALID);
        }

        int n = db.update("""
            UPDATE recycle_item SET actual_grade=?, deal_price=?, inspection_result=?, grade=?, flaw_desc=?,
                                    qc_condition=?, qc_condition_score=?
            WHERE id=? AND recycle_order_id=?
            """, actualGrade, dealPrice, result, actualGrade, flaw, qcCondition, qcScore, itemId, orderId);
        if (n != 1) throw new BusinessException(ErrorCode.MISSING);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", itemId);
        out.put("actualGrade", actualGrade);
        out.put("dealPrice", dealPrice);
        out.put("inspectionResult", result);
        out.put("flawDesc", flaw);
        out.put("qcCondition", qcCondition);
        out.put("qcConditionScore", qcScore);
        return out;
    }

    // ---------- 完成质检（整单 PRICED）----------

    @Transactional
    void completeInspection(long orderId) {
        var order = db.queryForList("SELECT status FROM recycle_order WHERE id=?", orderId);
        if (order.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        if (!"QUALITY_CHECKING".equals(String.valueOf(order.get(0).get("status"))))
            throw new BusinessException(ErrorCode.CONFLICT);
        // 所有明细都必须已有质检结论，避免漏检明细按 0 元结算。
        Integer uninspected = db.queryForObject(
            "SELECT COUNT(*) FROM recycle_item WHERE recycle_order_id=? AND inspection_result IS NULL",
            Integer.class, orderId);
        if (uninspected != null && uninspected > 0) throw new BusinessException(ErrorCode.CONFLICT);
        int n = db.update(
            "UPDATE recycle_order SET status='PRICED' WHERE id=? AND status='QUALITY_CHECKING'", orderId);
        if (n != 1) throw new BusinessException(ErrorCode.CONFLICT);
    }

    // ---------- 结算（用户确认后 SETTLED，入账余额 + 入库联动）----------

    @Transactional
    void settle(long orderId) {
        // USER_CONFIRMED → SETTLED，禁止跳跃。
        int n = db.update(
            "UPDATE recycle_order SET status='SETTLED' WHERE id=? AND status='USER_CONFIRMED'", orderId);
        if (n != 1) throw new BusinessException(ErrorCode.CONFLICT);

        var order = db.queryForList(
            "SELECT member_id,order_no FROM recycle_order WHERE id=?", orderId).get(0);
        long memberId = ((Number) order.get("member_id")).longValue();
        String orderNo = String.valueOf(order.get("order_no"));

        var items = db.queryForList(
            "SELECT id,item_type,isbn,actual_grade,deal_price,category_name,brand,clothing_desc,images,inspection_result FROM recycle_item WHERE recycle_order_id=?",
            orderId);

        BigDecimal total = BigDecimal.ZERO;
        for (var item : items) {
            String result = String.valueOf(item.get("inspection_result"));
            if ("FAIL".equals(result)) continue; // 质检不通过不入账不入库。
            // 防御：非法终态（非 PASS/FAIL）说明上游写入未受控，中止结算防账实分离。
            if (!"PASS".equals(result)) throw new BusinessException(ErrorCode.INTERNAL);
            BigDecimal price = item.get("deal_price") == null ? BigDecimal.ZERO
                : new BigDecimal(String.valueOf(item.get("deal_price")));
            total = total.add(price);
            // 入库联动。
            String type = String.valueOf(item.get("item_type"));
            if ("BOOK".equals(type)) {
                inboundBook(item);
            } else {
                inboundClothing(item);
            }
        }

        if (total.signum() > 0) {
            balanceService.credit(memberId, total, "RECYCLE_SETTLE", orderId, orderNo);
        }
    }

    // ---------- 入库联动 ----------

    /** 图书入库：关联已有 ISBN 加库存到对应 SKU，无则新建商品草稿。 */
    private void inboundBook(Map<String, Object> item) {
        String isbn = String.valueOf(item.get("isbn"));
        String grade = item.get("actual_grade") == null ? "GOOD" : String.valueOf(item.get("actual_grade"));
        BigDecimal deal = item.get("deal_price") == null ? new BigDecimal("10")
            : new BigDecimal(String.valueOf(item.get("deal_price")));
        Long recycleItemId = item.get("id") == null ? null : ((Number) item.get("id")).longValue();

        // 同 ISBN 是否已有 book_product。
        var existing = db.queryForList(
            "SELECT product_id FROM book_product WHERE isbn=?", isbn);
        if (!existing.isEmpty()) {
            // 关联已有 ISBN：加库存到对应品相 SKU（无该品相 SKU 则新建）。
            long productId = ((Number) existing.get(0).get("product_id")).longValue();
            var sku = db.queryForList(
                "SELECT sku_id FROM book_sku WHERE isbn=? AND grade=?", isbn, grade);
            if (sku.isEmpty()) {
                // 新建 SKU（品相不存在），售价按回收价 + 毛利。
                db.update("""
                    INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty)
                    VALUES(?,?,?,?,1,0)
                    """, productId, isbn, grade, deal.multiply(new BigDecimal("1.5")));
            } else {
                db.update("UPDATE book_sku SET stock_qty=stock_qty+1 WHERE sku_id=?",
                    sku.get(0).get("sku_id"));
            }
            Long skuId = db.queryForList("SELECT sku_id FROM book_sku WHERE isbn=? AND grade=?", isbn, grade)
                .stream().findFirst().map(r -> ((Number) r.get("sku_id")).longValue()).orElse(null);
            // 回收结算即入库：草稿视为已入库确认（阶段九发布前置条件）。
            db.update("UPDATE product SET inbound_status='CONFIRMED', inbound_confirmed_at=COALESCE(inbound_confirmed_at,NOW(3)) WHERE id=? AND inbound_status='PENDING'", productId);
            linkRecycleItemAndCost(recycleItemId, productId, skuId, null, deal);
            return;
        }

        // 新建商品草稿（DRAFT，等待人工/AI 审核后上架）。
        var isbnMaster = db.queryForList(
            "SELECT title,author,publisher,category_id FROM book_isbn_master WHERE isbn=?", isbn);
        String title = isbnMaster.isEmpty() ? ("回收图书 " + isbn)
            : String.valueOf(isbnMaster.get(0).get("title"));
        String author = isbnMaster.isEmpty() ? null
            : String.valueOf(isbnMaster.get(0).get("author"));
        long categoryId = categoryIdFor("BOOK",
            isbnMaster.isEmpty() ? null : isbnMaster.get(0).get("category_id"), null);
        String productCode = "R" + System.currentTimeMillis() + String.format("%04d", (int) (Math.random() * 10000));
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO product(product_code,product_type,title,category_id,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at)
                VALUES(?,?,?,?,?,'QTY','DRAFT','RECYCLE','CONFIRMED',NOW(3))
                """, java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, productCode);
            ps.setString(2, "BOOK");
            ps.setString(3, title);
            ps.setLong(4, categoryId);
            ps.setBigDecimal(5, deal.multiply(new BigDecimal("1.5")));
            return ps;
        }, key);
        long productId = key.getKey().longValue();

        // book_product 关联。
        db.update("INSERT INTO book_product(product_id,product_type,isbn) VALUES(?,?,?)",
            productId, "BOOK", isbn);
        // 若 book_isbn_master 无该 ISBN，插入占位主数据（留待质检补录）。
        if (isbnMaster.isEmpty()) {
            db.update("""
                INSERT INTO book_isbn_master(isbn,title,author,source,data_status)
                VALUES(?,?,?,'RECYCLE','PENDING')
                """, isbn, title, author);
        }
        // book_sku 初始 1 件。
        db.update("""
            INSERT INTO book_sku(product_id,isbn,grade,sale_price,stock_qty,locked_qty)
            VALUES(?,?,?,?,1,0)
            """, productId, isbn, grade, deal.multiply(new BigDecimal("1.5")));
        Long skuId = db.queryForList("SELECT sku_id FROM book_sku WHERE isbn=? AND grade=?", isbn, grade)
            .stream().findFirst().map(r -> ((Number) r.get("sku_id")).longValue()).orElse(null);
        linkRecycleItemAndCost(recycleItemId, productId, skuId, null, deal);
    }

    /**
     * 回收入库联动定价底座：回写 recycle_item 的定价对象，并按实际回收成交价写入成本批次（一件一批，FIFO 出库）。
     * 成本批次是销售定价 L1（回收成本）与毛利率校验的唯一成本来源。
     */
    private void linkRecycleItemAndCost(Long recycleItemId, long productId, Long skuId, String itemCode, BigDecimal unitCost) {
        if (recycleItemId != null) {
            db.update("UPDATE recycle_item SET product_id=?, sku_id=?, item_code=? WHERE id=?",
                productId, skuId, itemCode, recycleItemId);
        }
        db.update("""
            INSERT INTO price_cost_batch(product_id,sku_id,item_code,source_type,source_ref,inbound_date,qty_in,qty_remaining,unit_cost)
            VALUES(?,?,?,'RECYCLE',?,CURDATE(),1,1,?)
            """, productId, skuId, itemCode, recycleItemId, unitCost);
    }

    /** 服装入库：生成 product 草稿 + clothing_item（结算即已收货，单品直接在库 IN_STOCK）。 */
    private void inboundClothing(Map<String, Object> item) {
        String categoryName = item.get("category_name") == null ? "服装" : String.valueOf(item.get("category_name"));
        String brand = item.get("brand") == null ? null : String.valueOf(item.get("brand"));
        String desc = item.get("clothing_desc") == null ? null : String.valueOf(item.get("clothing_desc"));
        BigDecimal deal = item.get("deal_price") == null ? new BigDecimal("10")
            : new BigDecimal(String.valueOf(item.get("deal_price")));
        Long recycleItemId = item.get("id") == null ? null : ((Number) item.get("id")).longValue();

        // 服装品类按名称映射到服装根下的子分类（上衣/外套/裤装/裙装等），找不到回退服装根分类。
        final long categoryId = categoryIdFor("CLOTHING", null, categoryName);

        String productCode = "C" + System.currentTimeMillis() + String.format("%04d", (int) (Math.random() * 10000));
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("""
                INSERT INTO product(product_code,product_type,title,category_id,sale_price,stock_mode,status,source,inbound_status,inbound_confirmed_at)
                VALUES(?,?,?,?,?,'UNIQUE','DRAFT','RECYCLE','CONFIRMED',NOW(3))
                """, java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, productCode);
            ps.setString(2, "CLOTHING");
            ps.setString(3, brand == null ? "回收服装" : brand + " " + categoryName);
            ps.setLong(4, categoryId);
            ps.setBigDecimal(5, deal.multiply(new BigDecimal("1.5")));
            return ps;
        }, key);
        long productId = key.getKey().longValue();

        String itemCode = "RC" + System.currentTimeMillis() + String.format("%04d", (int) (Math.random() * 10000));
        db.update("""
            INSERT INTO clothing_item(product_id,product_type,item_code,kind,brand,flaw_desc,status)
            VALUES(?,?,?,?,?,?,'IN_STOCK')
            """, productId, "CLOTHING", itemCode, categoryName, brand, desc);
        linkRecycleItemAndCost(recycleItemId, productId, null, itemCode, deal);
    }

    /**
     * 入库商品分类解析（不再写死分类 id，分类可在管理端维护/重建）：
     * 1) 图书优先用 ISBN 主数据分类；
     * 2) 否则在对应商品类型（BOOK/CLOTHING，子分类继承根分类 product_type）下按名称找；图书不传名称直接用根分类；
     * 3) 找不到对应类型根分类时回退到任一可用分类，完全没有分类则报错（需先在商品管理维护分类）。
     */
    private long categoryIdFor(String productType, Object masterCategoryId, String name) {
        if (masterCategoryId != null) return ((Number) masterCategoryId).longValue();
        if (name != null && !name.isBlank()) {
            var named = db.queryForList("""
                SELECT c.id FROM category c
                LEFT JOIN category p ON p.id=c.parent_id
                WHERE c.name=? AND COALESCE(c.product_type,p.product_type)=?
                ORDER BY CASE WHEN c.parent_id IS NULL THEN 1 ELSE 0 END, c.id
                LIMIT 1
                """, name.trim(), productType);
            if (!named.isEmpty()) return ((Number) named.get(0).get("id")).longValue();
        }
        var roots = db.queryForList(
            "SELECT id FROM category WHERE parent_id IS NULL AND product_type=? ORDER BY id LIMIT 1",
            productType);
        if (!roots.isEmpty()) return ((Number) roots.get(0).get("id")).longValue();
        Long fallback = db.queryForObject("SELECT MIN(id) FROM category", Long.class);
        if (fallback == null) throw new BusinessException(ErrorCode.CONFLICT, "缺少商品分类，请先在商品管理中维护分类");
        return fallback;
    }
}
