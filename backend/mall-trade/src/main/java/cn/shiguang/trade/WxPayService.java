package cn.shiguang.trade;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 微信支付渠道抽象：
 *  - mock 实现（wxpay.mock=true，本地/测试默认）生成模拟调起参数，回调由 /api/pay/notify 模拟触发；
 *  - 真实实现（wxpay.mock=false，见 {@link WeChatPayService}）对接微信支付 APIv3（JSAPI），
 *    所有回调必须验签与解密，绝不静默降级为模拟支付。
 */
interface WxPayService {
    /** 预支付结果：prepayId 用于落库与复用，params 为小程序 wx.requestPayment 所需参数。 */
    record Prepay(String prepayId, Map<String, Object> params) {}

    /**
     * 已验签的查单结果或已解密的通知。支付成功时 totalCents 为订单总额（分）。
     * eventType: 微信事件类型（TRANSACTION.SUCCESS / REFUND.SUCCESS / REFUND.ABNORMAL / REFUND.CLOSED 等）；
     * payNo: 商户支付单号 out_trade_no；transactionNo: 微信支付单号；state: trade_state 或 refund_status；refundNo: 商户退款单号。
     */
    record ChannelResult(String eventType, String payNo, String transactionNo, String state, String refundNo, Long totalCents) {
        boolean success() { return "SUCCESS".equals(state); }
        boolean isRefund() { return eventType != null && eventType.startsWith("REFUND."); }
    }

    boolean isMock();

    /** 生成预支付参数（JSAPI 下单），openid 为会员在商户 AppID 下的 openid，description 为商品描述。 */
    Prepay prepay(String payNo, BigDecimal amount, String openid, String description);

    /** 使用已创建的预支付单重新生成调起支付参数（重复点击支付复用同一支付单）。 */
    Map<String, Object> repayParams(String prepayId);

    /** 校验并解密回调通知；真实渠道必须验签，失败即抛 WECHAT 异常。 */
    ChannelResult verifyNotify(String body, String timestamp, String nonce, String signature, String serial);

    /** 申请退款，返回渠道受理状态：SUCCESS（已到账）或 PROCESSING（处理中，等待退款回调）。 */
    String refund(String payNo, String refundNo, BigDecimal refundAmount, BigDecimal totalAmount, String reason);

    /** 查询退款单当前状态。只有渠道明确返回退款单不存在才返回 NOT_FOUND。 */
    String queryRefund(String refundNo);

    /** 关闭未支付订单（真实渠道调用 /v3/pay/transactions/out-trade-no/{payNo}/close；mock 无操作）。 */
    void close(String payNo);

    /** 查单和回调共用相同的交易号、金额校验，不能仅凭状态字符串入账。 */
    ChannelResult queryTradeState(String payNo);
}
