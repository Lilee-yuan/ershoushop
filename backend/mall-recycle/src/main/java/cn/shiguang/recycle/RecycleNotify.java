package cn.shiguang.recycle;

import cn.shiguang.common.WxNotify;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 回收域订阅消息：质检出价完成，提醒会员查看报价并确认。失败仅告警，不阻塞质检主流程。
 * 模板字段键（thing1/amount1…）须与微信后台所选模板保持一致，模板 ID 为空则由 WxNotify 跳过。
 */
@Component
class RecycleNotify {
    private static final Logger log = LoggerFactory.getLogger(RecycleNotify.class);
    private final JdbcTemplate db;
    private final WxNotify wxNotify;
    @Value("${wx.subscribe.tmpl-recycle-quoted:}") String tmplQuoted;

    RecycleNotify(JdbcTemplate db, WxNotify wxNotify) {
        this.db = db;
        this.wxNotify = wxNotify;
    }

    /** 出价完成：thing1=回收单号 amount1=质检报价总额（仅 PASS 件）。 */
    void quoted(long orderId) {
        try {
            var rows = db.queryForList("""
                SELECT r.order_no, m.openid,
                       COALESCE(SUM(CASE WHEN ri.inspection_result = 'PASS' THEN ri.deal_price ELSE 0 END), 0) AS total
                FROM recycle_order r
                JOIN member m ON m.id = r.member_id
                LEFT JOIN recycle_item ri ON ri.recycle_order_id = r.id
                WHERE r.id = ? GROUP BY r.order_no, m.openid
                """, orderId);
            if (rows.isEmpty()) return;
            var r = rows.get(0);
            Map<String, String> data = new LinkedHashMap<>();
            data.put("thing1", String.valueOf(r.get("order_no")));
            data.put("amount1", String.valueOf(r.get("total")));
            wxNotify.send(String.valueOf(r.get("openid")), tmplQuoted, data, "pages/recycle/detail?id=" + orderId);
        } catch (RuntimeException e) {
            log.warn("回收出价订阅消息发送失败 orderId={}：{}", orderId, e.getMessage());
        }
    }
}
