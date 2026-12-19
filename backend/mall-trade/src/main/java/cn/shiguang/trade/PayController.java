package cn.shiguang.trade;

import cn.shiguang.common.*;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 支付接口：发起支付、回调（mock 模拟 / 微信支付 V3 验签）、退款回调、查询状态。 */
@RestController
class PayController {
    private static final Logger log = LoggerFactory.getLogger(PayController.class);
    private final PayService service;
    private final RefundService refundService;
    private final WxPayService wxPay;
    private final boolean wxpayMock;

    PayController(PayService service, RefundService refundService, WxPayService wxPay,
                  @Value("${wxpay.mock:true}") boolean wxpayMock) {
        this.service = service;
        this.refundService = refundService;
        this.wxPay = wxPay;
        this.wxpayMock = wxpayMock;
    }

    @NeedLogin
    @PostMapping("/api/order/{id}/pay")
    Result<?> pay(@CurrentUser Identity user, @PathVariable long id) {
        return Result.ok(service.pay(user, id));
    }

    /** 会员使用账户余额支付整单（余额不足拒绝；成功后订单直接 PAID 并消耗预留库存）。 */
    @NeedLogin
    @PostMapping("/api/order/{id}/pay-balance")
    Result<?> payWithBalance(@CurrentUser Identity user, @PathVariable long id) {
        return Result.ok(service.payWithBalance(user, id));
    }

    /**
     * 支付结果回调：
     *  - mock 模式（wxpay.mock=true）：接收 JSON {payNo,success,transactionNo}，仅供本地/测试脚本触发；
     *  - 真实模式（wxpay.mock=false）：必须携带 Wechatpay-Timestamp/Nonce/Signature/Serial 并通过平台证书验签，
     *    再用 APIv3 密钥 AES-256-GCM 解密资源；处理成功返回 HTTP 200 {"code":"SUCCESS"}，失败返回 500 {"code":"FAIL"} 触发微信重试。
     */
    @PostMapping("/api/pay/notify")
    Object notify(@RequestBody(required = false) String rawBody, @RequestHeader Map<String, String> headers) {
        if (wxpayMock) {
            NotifyReq req;
            try {
                req = Json.mapper.readValue(rawBody == null || rawBody.isBlank() ? "{}" : rawBody, NotifyReq.class);
            } catch (Exception e) {
                throw new BusinessException(ErrorCode.INVALID);
            }
            var result = service.notify(new WxPayService.ChannelResult("MOCK", req.payNo(), req.transactionNo(),
                    req.success() ? "SUCCESS" : "FAILED", null, null));
            if (!req.success()) throw new BusinessException(ErrorCode.CONFLICT, "模拟支付失败");
            return Result.ok(result);
        }
        try {
            WxPayService.ChannelResult r = verify(rawBody, headers);
            if (r.isRefund()) {
                refundService.handleNotify(r);
            } else {
                service.notify(r);
            }
            return wechatAck(true, "成功");
        } catch (BusinessException e) {
            log.warn("微信支付回调处理失败：{}", e.getMessage());
            return wechatAck(false, e.getMessage() == null ? "处理失败" : e.getMessage());
        } catch (Exception e) {
            log.error("微信支付回调处理异常", e);
            return wechatAck(false, "处理失败");
        }
    }

    /**
     * 微信退款结果通知（真实模式验签解密后更新退款单并释放库存；mock 模式不存在渠道回调，返回 404）。
     */
    @PostMapping("/api/pay/refund-notify")
    Object refundNotify(@RequestBody(required = false) String rawBody, @RequestHeader Map<String, String> headers) {
        if (wxpayMock) throw new BusinessException(ErrorCode.MISSING);
        try {
            WxPayService.ChannelResult r = verify(rawBody, headers);
            if (!r.isRefund()) {
                return wechatAck(false, "退款回调事件不匹配");
            }
            refundService.handleNotify(r);
            return wechatAck(true, "成功");
        } catch (BusinessException e) {
            log.warn("微信退款回调处理失败：{}", e.getMessage());
            return wechatAck(false, e.getMessage() == null ? "处理失败" : e.getMessage());
        } catch (Exception e) {
            log.error("微信退款回调处理异常", e);
            return wechatAck(false, "处理失败");
        }
    }

    @NeedLogin
    @GetMapping("/api/order/{id}/pay-status")
    Result<?> payStatus(@CurrentUser Identity user, @PathVariable long id) {
        return Result.ok(service.payStatus(user, id));
    }

    private WxPayService.ChannelResult verify(String body, Map<String, String> headers) {
        return wxPay.verifyNotify(body, header(headers, "wechatpay-timestamp"), header(headers, "wechatpay-nonce"),
                header(headers, "wechatpay-signature"), header(headers, "wechatpay-serial"));
    }

    private static ResponseEntity<Map<String, String>> wechatAck(boolean ok, String message) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", ok ? "SUCCESS" : "FAIL");
        body.put("message", message);
        return ResponseEntity.status(ok ? HttpStatus.OK : HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    private static String header(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    record NotifyReq(String payNo, boolean success, String transactionNo) {}
}
