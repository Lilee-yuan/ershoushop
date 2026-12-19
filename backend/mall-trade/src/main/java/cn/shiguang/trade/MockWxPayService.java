package cn.shiguang.trade;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Mock 微信支付：wxpay.mock=true（本地/测试默认）时启用，生成模拟调起参数。
 * 模拟异步回调由小程序/测试脚本调用 /api/pay/notify 触发；不进行任何真实渠道通信。
 */
@Service
@ConditionalOnProperty(name = "wxpay.mock", havingValue = "true", matchIfMissing = true)
class MockWxPayService implements WxPayService {
    @Override
    public boolean isMock() {
        return true;
    }

    @Override
    public Prepay prepay(String payNo, BigDecimal amount, String openid, String description) {
        String prepayId = "mock_" + payNo;
        return new Prepay(prepayId, repayParams(prepayId));
    }

    @Override
    public Map<String, Object> repayParams(String prepayId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("timeStamp", String.valueOf(System.currentTimeMillis() / 1000));
        params.put("nonceStr", java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        params.put("package", "prepay_id=" + (prepayId == null || prepayId.isBlank() ? "mock" : prepayId));
        params.put("signType", "RSA");
        params.put("paySign", "mock-signature");
        return params;
    }

    @Override
    public ChannelResult verifyNotify(String body, String timestamp, String nonce, String signature, String serial) {
        throw new cn.shiguang.common.BusinessException(cn.shiguang.common.ErrorCode.WECHAT, "mock 支付模式不支持渠道回调验签");
    }

    @Override
    public String refund(String payNo, String refundNo, BigDecimal refundAmount, BigDecimal totalAmount, String reason) {
        return "SUCCESS";
    }

    @Override
    public String queryRefund(String refundNo) {
        return "SUCCESS";
    }

    @Override
    public void close(String payNo) {}

    @Override
    public ChannelResult queryTradeState(String payNo) {
        return new ChannelResult("QUERY", payNo, null, "NOTPAY", null, null);
    }
}
