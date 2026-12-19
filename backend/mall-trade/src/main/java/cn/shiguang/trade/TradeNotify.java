package cn.shiguang.trade;

import cn.shiguang.common.AfterCommit;
import cn.shiguang.common.WxNotify;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 交易域订阅消息：发货提醒、退款结果。失败仅告警，绝不阻塞交易主流程。
 * 模板字段键（thing1/thing2/amount1…）须与微信后台所选模板保持一致，模板 ID 为空则由 WxNotify 跳过。
 */
@Component
class TradeNotify {
    private static final Logger log = LoggerFactory.getLogger(TradeNotify.class);
    private final JdbcTemplate db;
    private final WxNotify wxNotify;
    @Value("${wx.subscribe.tmpl-order-shipped:}") String tmplShipped;
    @Value("${wx.subscribe.tmpl-refund-result:}") String tmplRefund;

    TradeNotify(JdbcTemplate db, WxNotify wxNotify) {
        this.db = db;
        this.wxNotify = wxNotify;
    }

    /** 发货提醒：thing1=订单号 thing2=物流单号。 */
    void orderShipped(long orderId) {
        try {
            var rows = db.queryForList("""
                SELECT o.order_no, o.tracking_no, m.openid FROM order_master o
                JOIN member m ON m.id = o.member_id WHERE o.id = ?
                """, orderId);
            if (rows.isEmpty()) return;
            var r = rows.get(0);
            Map<String, String> data = new LinkedHashMap<>();
            data.put("thing1", str(r.get("order_no")));
            data.put("thing2", str(r.get("tracking_no")));
            sendAfterCommit(orderId, str(r.get("openid")), tmplShipped, data);
        } catch (RuntimeException e) {
            log.warn("发货订阅消息发送失败 orderId={}：{}", orderId, e.getMessage());
        }
    }

    /** 退款结果：thing1=订单号 amount1=退款金额 thing2=结果说明。 */
    void refundResult(long orderId, String amount, String result) {
        try {
            var rows = db.queryForList("""
                SELECT o.order_no, m.openid FROM order_master o
                JOIN member m ON m.id = o.member_id WHERE o.id = ?
                """, orderId);
            if (rows.isEmpty()) return;
            var r = rows.get(0);
            Map<String, String> data = new LinkedHashMap<>();
            data.put("thing1", str(r.get("order_no")));
            data.put("amount1", amount == null || amount.isBlank() ? "0.00" : amount);
            data.put("thing2", result);
            sendAfterCommit(orderId, str(r.get("openid")), tmplRefund, data);
        } catch (RuntimeException e) {
            log.warn("退款结果订阅消息发送失败 orderId={}：{}", orderId, e.getMessage());
        }
    }

    private void sendAfterCommit(long orderId, String openid, String template, Map<String, String> data) {
        AfterCommit.run(() -> {
            try {
                wxNotify.send(openid, template, data, "pages/order/detail?id=" + orderId);
            } catch (RuntimeException e) {
                log.warn("交易订阅发送失败 orderId={}", orderId, e);
            }
        });
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
