package cn.shiguang.ai;

import cn.shiguang.common.BizLogger;
import cn.shiguang.common.StockConsumedEvent;
import cn.shiguang.common.StockReturnedEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 交易状态变更与成本分摊使用同一连接。成本明细故障只回滚到保存点，避免留下半笔分摊。 */
@Service
public class StockCostLedger {
    private static final Logger log = LoggerFactory.getLogger(StockCostLedger.class);
    private final JdbcTemplate db;
    private final TransactionTemplate nested;

    StockCostLedger(JdbcTemplate db, PlatformTransactionManager manager) {
        this.db = db;
        nested = new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @EventListener
    public void onStockConsumed(StockConsumedEvent e) {
        try {
            nested.executeWithoutResult(tx -> consumeFifo(e.productId(), e.skuId(), e.itemCode(),
                    e.quantity(), e.orderItemId()));
        } catch (RuntimeException ex) {
            log.error("成本分摊失败，请按订单行核对 orderItemId={}", e.orderItemId(), ex);
        }
    }

    /** 仅 CONSUMED → RELEASED 成功的订单行触发。按实际分摊原路恢复，保留出库流水和入库日期。 */
    @EventListener
    public void onStockReturned(StockReturnedEvent e) {
        try {
            nested.executeWithoutResult(tx -> {
                var issues = db.queryForList("""
                    SELECT batch_id,qty FROM price_cost_issue
                    WHERE order_item_id=? AND product_id=? ORDER BY id
                    """, e.orderItemId(), e.productId());
                for (var issue : issues) {
                    int qty = ((Number) issue.get("qty")).intValue();
                    int changed = db.update("""
                        UPDATE price_cost_batch SET qty_remaining=qty_remaining+?
                        WHERE id=? AND product_id=? AND qty_remaining+?<=qty_in
                        """, qty, issue.get("batch_id"), e.productId(), qty);
                    if (changed != 1) throw new IllegalStateException("退回数量超过原始入库批次");
                }
            });
        } catch (RuntimeException ex) {
            log.error("退库成本恢复失败，请按订单行核对 orderItemId={}", e.orderItemId(), ex);
        }
    }

    private int consumeFifo(long productId, Long skuId, String itemCode, int quantity, Long orderItemId) {
        if (quantity <= 0) return 0;
        List<Map<String, Object>> rows = skuId != null
                ? db.queryForList("""
                    SELECT id, qty_remaining, unit_cost FROM price_cost_batch
                    WHERE product_id=? AND sku_id=? AND qty_remaining>0 ORDER BY inbound_date ASC, id ASC FOR UPDATE
                    """, productId, skuId)
                : db.queryForList("""
                    SELECT id, qty_remaining, unit_cost FROM price_cost_batch
                    WHERE product_id=? AND sku_id IS NULL AND qty_remaining>0 ORDER BY inbound_date ASC, id ASC FOR UPDATE
                    """, productId);
        int need = quantity;
        int issued = 0;
        for (var r : rows) {
            if (need <= 0) break;
            long batchId = ((Number) r.get("id")).longValue();
            int remain = PricingPolicyService.num(r.get("qty_remaining"));
            BigDecimal unitCost = PricingPolicyService.dec(r.get("unit_cost"));
            int take = Math.min(remain, need);
            if (db.update("UPDATE price_cost_batch SET qty_remaining=qty_remaining-? WHERE id=? AND qty_remaining>=?",
                    take, batchId, take) != 1) throw new IllegalStateException("成本批次剩余数量不足");
            BigDecimal amount = unitCost.multiply(BigDecimal.valueOf(take)).setScale(2, RoundingMode.HALF_UP);
            db.update("""
                INSERT INTO price_cost_issue(batch_id,product_id,sku_id,item_code,order_item_id,qty,unit_cost,amount)
                VALUES(?,?,?,?,?,?,?,?)
                """, batchId, productId, skuId, itemCode, orderItemId, take, unitCost, amount);
            need -= take;
            issued += take;
        }
        if (issued < quantity) {
            log.warn("成本批次不足：product={} sku={} 需分摊 {} 实分摊 {}（历史库存可能缺少成本批次）", productId, skuId, quantity, issued);
        }
        if (issued > 0) {
            BizLogger.stockChange(productId, skuId, itemCode, "FIFO_ISSUE", issued, orderItemId, "COST_BATCH");
        }
        return issued;
    }
}
