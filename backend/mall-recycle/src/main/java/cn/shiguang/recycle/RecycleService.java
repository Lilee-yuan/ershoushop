package cn.shiguang.recycle;

import cn.shiguang.common.BusinessException;
import cn.shiguang.common.ErrorCode;
import cn.shiguang.common.Identity;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 回收单核心流程（用户端视角）。
 *
 * 状态机：SUBMITTED → COLLECTED → QUALITY_CHECKING → PRICED → USER_CONFIRMED/USER_REJECTED → SETTLED。
 * 约束：状态流转禁止跳跃；金额统一 BigDecimal；余额变动必须 balance_log 双写审计。
 */
@Service
class RecycleService {
    private final JdbcTemplate db;
    private final ExternalBookDataService bookData;
    private final ExternalRecycleSystemService recycleSystem;
    private final PricingRuleEngine engine;
    private final SalePricingLinkService pricingLink;

    RecycleService(JdbcTemplate db, ExternalBookDataService bookData,
                   ExternalRecycleSystemService recycleSystem, PricingRuleEngine engine,
                   SalePricingLinkService pricingLink) {
        this.db = db;
        this.bookData = bookData;
        this.recycleSystem = recycleSystem;
        this.engine = engine;
        this.pricingLink = pricingLink;
    }

    record CreateReq(String channel, List<Map<String, Object>> items) {}
    record ItemReq(String itemType, String isbn, String selfGrade, String categoryName,
                   String brand, String desc, List<String> images, Map<String, String> condition) {
        /** 兼容旧调用：无结构化品相清单。 */
        ItemReq(String itemType, String isbn, String selfGrade, String categoryName,
                String brand, String desc, List<String> images) {
            this(itemType, isbn, selfGrade, categoryName, brand, desc, images, null);
        }
    }

    // ---------- 创建回收单 ----------

    @Transactional
    Map<String, Object> create(Identity user, String channel, List<ItemReq> items) {
        if (channel == null || !("HOME".equals(channel) || "COURIER".equals(channel)))
            throw new BusinessException(ErrorCode.INVALID);
        if (items == null || items.isEmpty()) throw new BusinessException(ErrorCode.INVALID);

        String orderNo = recycleNo();
        long orderId = insertOrder(orderNo, user.id(), channel);

        for (ItemReq item : items) {
            insertItem(orderId, item);
        }

        // 提交到遗留系统（mock 或 legacy），失败降级本地单号。
        String externalNo = recycleSystem.submitOrder(orderNo, channel);
        db.update("UPDATE recycle_order SET quote_version=quote_version WHERE id=?", orderId);

        Map<String, Object> out = new HashMap<>();
        out.put("orderId", orderId);
        out.put("orderNo", orderNo);
        out.put("status", "SUBMITTED");
        out.put("externalOrderNo", externalNo);
        out.put("items", listItems(orderId));
        return out;
    }

    private long insertOrder(String orderNo, long memberId, String channel) {
        KeyHolder key = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement(
                "INSERT INTO recycle_order(order_no,member_id,channel,status) VALUES(?,?,?,'SUBMITTED')",
                java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, orderNo);
            ps.setLong(2, memberId);
            ps.setString(3, channel);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private void insertItem(long orderId, ItemReq item) {
        String type = item.itemType() == null ? "BOOK" : item.itemType();
        if ("BOOK".equals(type)) {
            // 图书：按结构化品相清单定品相 → 调 ISBN 主数据回显书目 → 算明细报价（与估价预览同一口径）。
            String isbn = item.isbn();
            if (isbn == null || isbn.isBlank()) throw new BusinessException(ErrorCode.INVALID);
            BookConditionRubric.Result condition = BookConditionRubric.evaluate(item.condition());
            if (!condition.valid()) throw new BusinessException(ErrorCode.INVALID, condition.error());
            if (item.images() == null || item.images().size() < 2) {
                throw new BusinessException(ErrorCode.INVALID,
                    "请上传至少 2 张图书实拍照片（封面/书脊 + 版权页或瑕疵处）");
            }
            Map<String, Object> quote = quoteBook(isbn.trim(), condition.grade(), condition);
            BigDecimal estimate = (BigDecimal) quote.get("estimatePrice");
            db.update("""
                INSERT INTO recycle_item(recycle_order_id,item_type,isbn,self_grade,self_condition,self_condition_score,
                                         estimate_price,title,author,images)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """, orderId, type, isbn.trim(), condition.grade(),
                Json.mapper.valueToTree(condition.answers()).toString(), condition.score(),
                estimate, (String) quote.get("title"), (String) quote.get("author"),
                Json.mapper.valueToTree(item.images()).toString());
        } else if ("CLOTHING".equals(type)) {
            // 服装：按结构化品相清单定品相 → 按品类基础价与行情计算预估回收价，要求至少 2 张实拍。
            ClothingConditionRubric.Result condition = ClothingConditionRubric.evaluate(item.condition());
            if (!condition.valid()) throw new BusinessException(ErrorCode.INVALID, condition.error());
            if (item.images() == null || item.images().size() < 2) {
                throw new BusinessException(ErrorCode.INVALID,
                    "请上传至少 2 张服装实拍照片（整体平铺 + 水洗标或瑕疵处）");
            }
            Map<String, Object> quote = quoteClothing(item.categoryName(), condition.grade(), condition);
            BigDecimal estimate = (BigDecimal) quote.get("estimatePrice");
            db.update("""
                INSERT INTO recycle_item(recycle_order_id,item_type,category_name,brand,clothing_desc,images,
                                         self_grade,self_condition,self_condition_score,estimate_price)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """, orderId, type, item.categoryName(), item.brand(), item.desc(),
                Json.mapper.valueToTree(item.images()).toString(), condition.grade(),
                Json.mapper.valueToTree(condition.answers()).toString(), condition.score(), estimate);
        } else {
            throw new BusinessException(ErrorCode.INVALID);
        }
    }

    // ---------- 估价预览 ----------

    /**
     * 在线估价：按与下单相同的规则逐件试算，返回明细（书名/品类、基础价、品相系数、行情系数、动销联动理由）
     * 与合计预估回收价。不落库、不校验登录；空 ISBN / 未选品类等缺项以 valid=false 返回，便于表单实时提示。
     */
    Map<String, Object> estimate(List<ItemReq> items) {
        if (items == null || items.isEmpty()) throw new BusinessException(ErrorCode.INVALID);
        if (items.size() > 50) throw new BusinessException(ErrorCode.INVALID);
        List<Map<String, Object>> rows = new ArrayList<>(items.size());
        BigDecimal total = BigDecimal.ZERO;
        int validCount = 0, bookCount = 0, clothingCount = 0;
        for (int i = 0; i < items.size(); i++) {
            ItemReq item = items.get(i);
            String type = item.itemType() == null || item.itemType().isBlank() ? "BOOK" : item.itemType();
            Map<String, Object> row;
            if ("BOOK".equals(type)) {
                String isbn = item.isbn() == null ? "" : item.isbn().trim();
                if (isbn.isEmpty()) {
                    row = invalidRow(i, "BOOK", "请填写图书 ISBN");
                } else if (!isbn.matches("\\d{13}|\\d{10}|\\d{9}[\\dXx]")) {
                    row = invalidRow(i, "BOOK", "ISBN 应为 10 位或 13 位（末位可为 X）");
                } else {
                    BookConditionRubric.Result condition = BookConditionRubric.evaluate(item.condition());
                    if (!condition.valid()) {
                        row = invalidRow(i, "BOOK", condition.error());
                    } else {
                        row = quoteBook(isbn, condition.grade(), condition);
                        validCount++;
                        bookCount++;
                    }
                }
            } else if ("CLOTHING".equals(type)) {
                String categoryName = item.categoryName() == null ? "" : item.categoryName().trim();
                if (categoryName.isEmpty()) {
                    row = invalidRow(i, "CLOTHING", "请选择服装品类");
                } else {
                    ClothingConditionRubric.Result condition = ClothingConditionRubric.evaluate(item.condition());
                    if (!condition.valid()) {
                        row = invalidRow(i, "CLOTHING", condition.error());
                    } else {
                        row = quoteClothing(categoryName, condition.grade(), condition);
                        validCount++;
                        clothingCount++;
                    }
                }
            } else {
                throw new BusinessException(ErrorCode.INVALID);
            }
            row.putIfAbsent("index", i);
            if (Boolean.TRUE.equals(row.get("valid")) && row.get("estimatePrice") instanceof BigDecimal price) {
                total = total.add(price);
            }
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows);
        out.put("itemCount", items.size());
        out.put("validCount", validCount);
        out.put("bookCount", bookCount);
        out.put("clothingCount", clothingCount);
        out.put("estimateTotal", total.setScale(2, java.math.RoundingMode.HALF_UP));
        return out;
    }

    private Map<String, Object> invalidRow(int index, String type, String error) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("index", index);
        row.put("itemType", type);
        row.put("valid", false);
        row.put("error", error);
        return row;
    }

    // ---------- 定价 ----------

    Map<String, Object> quoteBook(String isbn, String selfGrade) {
        return quoteBook(isbn, selfGrade, null);
    }

    /** 图书报价：condition 为结构化品相清单评分结果时，品相由清单确定性推导，不再使用自评口头等级。 */
    Map<String, Object> quoteBook(String isbn, String selfGrade, BookConditionRubric.Result condition) {
        String grade = condition != null ? condition.grade() : normalizeGrade(selfGrade);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("itemType", "BOOK");
        out.put("isbn", isbn);
        String[] meta = resolveBookMeta(isbn);
        out.put("title", meta[0]);
        out.put("author", meta[1]);
        out.put("publisher", meta[2]);
        out.put("known", "1".equals(meta[3]));
        out.put("selfGrade", grade);

        var rows = db.queryForList("""
            SELECT b.category_id, MAX(s.sale_price) AS max_price, SUM(s.stock_qty) AS total_stock
            FROM book_isbn_master b
            LEFT JOIN book_sku s ON s.isbn = b.isbn
            WHERE b.isbn = ?
            GROUP BY b.category_id
            """, isbn);
        Long categoryId = null;
        BigDecimal basePrice;
        BigDecimal marketFactor = BigDecimal.ONE;
        BigDecimal boost = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        if (rows.isEmpty()) {
            // 未知 ISBN：按默认图书分类基础价，同样叠加最新周期的回收联动系数。
            basePrice = new BigDecimal("20");
            out.put("matched", false);
        } else {
            var r = rows.get(0);
            categoryId = r.get("category_id") == null ? 1L : ((Number) r.get("category_id")).longValue();
            basePrice = basePrice(categoryId);
            marketFactor = marketFactor(categoryId);
            BigDecimal maxPrice = r.get("max_price") == null ? null : new BigDecimal(String.valueOf(r.get("max_price")));
            int totalStock = r.get("total_stock") == null ? 0 : ((Number) r.get("total_stock")).intValue();
            BigDecimal[] adj = engine.bookAdjustment(maxPrice, totalStock,
                new BigDecimal("15"), new BigDecimal("0.10"), 3, new BigDecimal("0.10"));
            boost = adj[0];
            discount = adj[1];
            out.put("matched", true);
            out.put("maxSalePrice", maxPrice);
            out.put("stockQty", totalStock);
        }
        // 阶段十联动：读取上个已完成周期的销售定价因子（同 ISBN 库存/近30天销量），折算回收行情系数。
        SalePricingLinkService.Link link = pricingLink.bookLink(isbn);
        BigDecimal linkedMarket = marketFactor.multiply(link.factor()).setScale(4, java.math.RoundingMode.HALF_UP);
        BigDecimal estimate = engine.price(basePrice, PricingRuleEngine.DEFAULT_GRADE_FACTORS,
            grade, linkedMarket, boost, discount);
        fillQuote(out, categoryId, basePrice, grade, marketFactor, link, linkedMarket, boost, discount, estimate);
        appendCondition(out, condition);
        return out;
    }

    private void appendCondition(Map<String, Object> out, BookConditionRubric.Result condition) {
        if (condition == null) return;
        out.put("conditionScore", condition.score());
        out.put("conditionAnswers", condition.answers());
        out.put("conditionDefects", condition.defects());
        List<Map<String, Object>> selections = new ArrayList<>();
        for (BookConditionRubric.Selection s : condition.selections()) {
            Map<String, Object> sel = new LinkedHashMap<>();
            sel.put("key", s.key());
            sel.put("label", s.label());
            sel.put("option", s.option());
            sel.put("optionLabel", s.optionLabel());
            sel.put("deduction", s.deduction());
            sel.put("reject", s.reject());
            selections.add(sel);
        }
        out.put("conditionSelections", selections);
    }

    Map<String, Object> quoteClothing(String categoryName, String selfGrade) {
        return quoteClothing(categoryName, selfGrade, null);
    }

    /** 服装报价：condition 为结构化品相清单评分结果时，品相由清单确定性推导，不再使用自评口头等级。 */
    Map<String, Object> quoteClothing(String categoryName, String selfGrade, ClothingConditionRubric.Result condition) {
        String grade = condition != null ? condition.grade() : normalizeGrade(selfGrade);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("itemType", "CLOTHING");
        out.put("categoryName", categoryName);
        out.put("selfGrade", grade);
        Long matchedId = resolveClothingCategory(categoryName);
        long categoryId = matchedId == null ? 2L : matchedId;
        BigDecimal basePrice = clothingRuleValue(categoryId, "base_price");
        BigDecimal marketFactor = clothingRuleValue(categoryId, "market_factor");
        SalePricingLinkService.Link link = pricingLink.clothingLink(categoryId);
        BigDecimal linkedMarket = marketFactor.multiply(link.factor()).setScale(4, java.math.RoundingMode.HALF_UP);
        BigDecimal estimate = engine.price(basePrice, PricingRuleEngine.DEFAULT_GRADE_FACTORS,
            grade, linkedMarket, BigDecimal.ZERO, BigDecimal.ZERO);
        fillQuote(out, categoryId, basePrice, grade, marketFactor, link, linkedMarket,
            BigDecimal.ZERO, BigDecimal.ZERO, estimate);
        if (condition != null) appendClothingCondition(out, condition);
        return out;
    }

    private void appendClothingCondition(Map<String, Object> out, ClothingConditionRubric.Result condition) {
        out.put("conditionScore", condition.score());
        out.put("conditionAnswers", condition.answers());
        out.put("conditionDefects", condition.defects());
        List<Map<String, Object>> selections = new ArrayList<>();
        for (ClothingConditionRubric.Selection s : condition.selections()) {
            Map<String, Object> sel = new LinkedHashMap<>();
            sel.put("key", s.key());
            sel.put("label", s.label());
            sel.put("option", s.option());
            sel.put("optionLabel", s.optionLabel());
            sel.put("deduction", s.deduction());
            sel.put("reject", s.reject());
            selections.add(sel);
        }
        out.put("conditionSelections", selections);
    }

    private void fillQuote(Map<String, Object> out, Long categoryId, BigDecimal basePrice, String grade,
                           BigDecimal marketFactor, SalePricingLinkService.Link link,
                           BigDecimal linkedMarket, BigDecimal boost, BigDecimal discount, BigDecimal estimate) {
        out.put("valid", true);
        out.put("categoryId", categoryId);
        out.put("grade", grade);
        out.put("gradeLabel", GRADE_LABELS.getOrDefault(grade, grade));
        out.put("basePrice", basePrice.setScale(2, java.math.RoundingMode.HALF_UP));
        out.put("gradeFactor", PricingRuleEngine.DEFAULT_GRADE_FACTORS.getOrDefault(grade, BigDecimal.ZERO));
        out.put("marketFactor", marketFactor.setScale(4, java.math.RoundingMode.HALF_UP));
        out.put("linkApplied", link.applied());
        out.put("linkFactor", link.factor());
        out.put("linkReason", link.reason());
        out.put("linkSnapshotDate", link.snapshotDate());
        out.put("linkStock", link.stock());
        out.put("linkSales30", link.sales30());
        out.put("effectiveMarketFactor", linkedMarket);
        out.put("bookBoost", boost);
        out.put("bookDiscount", discount);
        out.put("estimatePrice", estimate);
    }

    private static final Map<String, String> GRADE_LABELS = Map.of(
        "NEW", "全新", "LIKE_NEW", "几乎全新", "GOOD", "品相良好", "ACCEPTABLE", "可接受");

    private static String normalizeGrade(String grade) {
        return grade != null && PricingRuleEngine.DEFAULT_GRADE_FACTORS.containsKey(grade) ? grade : "GOOD";
    }

    /** 图书元数据：优先外部/遗留书库，缺失时回退本地 book_isbn_master。返回 [title, author, publisher, known("1"/"0")]。 */
    private String[] resolveBookMeta(String isbn) {
        var bd = bookData.findBook(isbn);
        if (bd.isPresent()) {
            var b = bd.get();
            return new String[]{b.title(), b.author(), b.publisher(), "1"};
        }
        try {
            var rows = db.queryForList(
                "SELECT title,author,publisher FROM book_isbn_master WHERE isbn=?", isbn);
            if (!rows.isEmpty()) {
                var r = rows.get(0);
                return new String[]{asString(r.get("title")), asString(r.get("author")),
                    asString(r.get("publisher")), "1"};
            }
        } catch (Exception ignored) {
            // 本地主数据表不可用时按未知 ISBN 估价。
        }
        return new String[]{null, null, null, "0"};
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private Long resolveClothingCategory(String categoryName) {
        if (categoryName == null || categoryName.isBlank()) return null;
        try {
            var rows = db.queryForList(
                "SELECT id FROM category WHERE name=? AND parent_id=2 ORDER BY id LIMIT 1", categoryName.trim());
            if (!rows.isEmpty() && rows.get(0).get("id") instanceof Number n) return n.longValue();
        } catch (Exception ignored) {
            // 分类表结构差异或缺失时按服装根分类估价。
        }
        return null;
    }

    /** 服装品类规则：优先命中品类自身规则，缺失时回退服装根分类（2）规则，仍无则用默认基础价 20 / 行情 1.0。 */
    private BigDecimal clothingRuleValue(long categoryId, String column) {
        BigDecimal value = ruleValue(categoryId, column);
        if (value == null && categoryId != 2L) value = ruleValue(2L, column);
        if (value != null) return value;
        return "base_price".equals(column) ? new BigDecimal("20") : BigDecimal.ONE;
    }

    private BigDecimal ruleValue(long categoryId, String column) {
        var rules = db.queryForList(
            "SELECT " + column + " FROM recycle_price_rule WHERE category_id=? ORDER BY version DESC LIMIT 1",
            categoryId);
        if (rules.isEmpty()) return null;
        return new BigDecimal(String.valueOf(rules.get(0).get(column)));
    }

    /** 品类基础价（从 recycle_price_rule 取最新版本，无则用默认值）。 */
    private BigDecimal basePrice(long categoryId) {
        BigDecimal value = ruleValue(categoryId, "base_price");
        return value == null ? new BigDecimal("20") : value;
    }

    private BigDecimal marketFactor(long categoryId) {
        BigDecimal value = ruleValue(categoryId, "market_factor");
        return value == null ? BigDecimal.ONE : value;
    }

    // ---------- 查询 ----------

    List<Map<String, Object>> list(Identity user) {
        return Json.camelRows(db.queryForList("""
            SELECT o.id,o.order_no,o.channel,o.status,o.created_at,
                   (SELECT COUNT(*) FROM recycle_item i WHERE i.recycle_order_id=o.id) AS item_count,
                   (SELECT COALESCE(SUM(i.estimate_price),0) FROM recycle_item i WHERE i.recycle_order_id=o.id) AS estimate_total,
                   (SELECT COALESCE(SUM(CASE WHEN i.inspection_result='PASS' THEN COALESCE(i.deal_price,0) ELSE 0 END),0)
                      FROM recycle_item i WHERE i.recycle_order_id=o.id) AS deal_total
            FROM recycle_order o WHERE o.member_id=? ORDER BY o.id DESC
            """, user.id()));
    }

    Map<String, Object> detail(Identity user, long orderId) {
        var orders = db.queryForList(
            "SELECT id,order_no,channel,status FROM recycle_order WHERE id=? AND member_id=?",
            orderId, user.id());
        if (orders.isEmpty()) throw new BusinessException(ErrorCode.MISSING);
        Map<String, Object> out = new LinkedHashMap<>(Json.camel(orders.get(0)));
        out.put("items", listItems(orderId));
        return out;
    }

    private List<Map<String, Object>> listItems(long orderId) {
        return Json.camelRows(db.queryForList("""
            SELECT id,item_type,isbn,title,author,category_name,brand,clothing_desc,images,
                   self_grade,self_condition,self_condition_score,actual_grade,qc_condition,qc_condition_score,
                   grade,estimate_price,deal_price,inspection_result,flaw_desc
            FROM recycle_item WHERE recycle_order_id=? ORDER BY id
            """, orderId));
    }

    // ---------- 用户确认 ----------

    @Transactional
    void confirmAccept(Identity user, long orderId) {
        confirm(user, orderId, "USER_CONFIRMED");
    }

    @Transactional
    void confirmReject(Identity user, long orderId) {
        confirm(user, orderId, "USER_REJECTED");
    }

    private void confirm(Identity user, long orderId, String target) {
        int n = db.update(
            "UPDATE recycle_order SET status=? WHERE id=? AND member_id=? AND status='PRICED'",
            target, orderId, user.id());
        if (n != 1) throw new BusinessException(ErrorCode.CONFLICT);
        if ("USER_CONFIRMED".equals(target)) {
            // 用户已确认报价：报价冻结，后续不再重算（结算只读取已确认的 deal_price）。
            db.update("UPDATE recycle_item SET priced_at=COALESCE(priced_at,NOW(3)) WHERE recycle_order_id=?", orderId);
        }
    }

    // ---------- 工具 ----------

    private String recycleNo() {
        return "R" + System.currentTimeMillis() + String.format("%04d", (int) (Math.random() * 10000));
    }
}
