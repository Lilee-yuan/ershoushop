# 微信支付 V3（JSAPI）与微信登录接入说明（阶段十二）

> 范围：`mall-trade` 的 `WeChatPayService` / `WxPayCrypto` / `PayController` / `RefundService` / `PayService`，`mall-auth` 的 `WeChatApi`，以及 `ProdGuard` / `application-prod.yml` / `deploy/` 配置。
> 当前状态：**代码实现与本地自动化验证（自签证书 + 本地桩服务器）通过；真实商户凭据联调未执行**（无真实商户号/证书/AppSecret），上线前按 §5 联调清单逐项验证。

## 1. 模式开关与生产约束

| 配置 | 本地/测试（默认） | 生产（`SPRING_PROFILES_ACTIVE=prod`） |
|---|---|---|
| `wxpay.mock` | `true`：`MockWxPayService` 返回模拟调起参数，`/api/pay/notify` 接受 `{payNo,success,transactionNo}` JSON | `false`：`WeChatPayService` 真实 APIv3；`/api/pay/notify` 必须通过验签与解密，拒绝任何模拟回调 |
| `wx.mock` | `true` + `local` profile：`MockWxApi`（`code=local`） | `false`：`WeChatApi` 调用 `jscode2session` |
| 降级策略 | — | 任何配置/签名/解密/网络错误统一抛 `WECHAT(50002)`，**绝不静默降级为模拟支付**；`ProdGuard` 在启动最早期拒绝 mock 开关、缺失商户参数、非 https 回调地址 |

## 2. 生产配置项（环境变量 / application-prod.yml）

| 环境变量 | yml 键 | 说明 |
|---|---|---|
| `WX_APPID` / `WX_SECRET` | `wx.appid` / `wx.secret` | 小程序 AppID / AppSecret（真实登录），ProdGuard 校验非空 |
| `WX_APPID`（`wx.api-base` 可选） | `wx.api-base` | 默认 `https://api.weixin.qq.com`，可指向本地桩服务联调 |
| `WXPAY_MCHID` | `wxpay.mchid` | 微信支付商户号 |
| `WXPAY_APPID` | `wxpay.appid` | 绑定商户号的小程序 AppID（JSAPI 下单必填，须与会员 openid 所属 AppID 一致） |
| `WXPAY_API_V3_KEY` | `wxpay.api-v3-key` | APIv3 密钥，**必须 32 字节**（用于回调/平台证书 AES-256-GCM 解密） |
| `WXPAY_SERIAL_NO` | `wxpay.serial-no` | 商户 API 证书序列号（请求 `Authorization` 中 `serial_no`） |
| `WXPAY_PRIVATE_KEY_PATH` | `wxpay.private-key-path` | 商户 API 私钥文件路径（`apiclient_key.pem`，PKCS#8 PEM）；容器内默认 `/app/secrets/apiclient_key.pem` |
| `WXPAY_PLATFORM_CERT_PATH` | `wxpay.platform-cert-path` | 可选：微信支付平台证书 PEM（可含多张）；不配置时首次需要验证时自动 `GET /v3/certificates` 下载并用 APIv3 密钥解密 |
| `WXPAY_NOTIFY_URL` | `wxpay.notify-url` | 支付结果回调，必须 `https://` 公网地址，如 `https://api.shiguang.example.com/api/pay/notify` |
| `WXPAY_REFUND_NOTIFY_URL` | `wxpay.refund-notify-url` | 退款结果回调，如 `https://api.shiguang.example.com/api/pay/refund-notify` |
| `WXPAY_API_BASE` | `wxpay.api-base` | 默认 `https://api.mch.weixin.qq.com`；单测/联调可指向桩服务 |

- 证书文件放入 `deploy/secrets/`（已在 `.gitignore` 中忽略），`docker-compose.prod.yml` 以只读方式挂载到 `/app/secrets`（建议目录 `700`、文件 `600`）；禁止把私钥或 APIv3 密钥写入仓库、镜像或日志。
- `ProdGuard` 额外校验：`wx.mock=false` 时 `WX_APPID`/`WX_SECRET` 非空；`wxpay.mock=false` 时 `WXPAY_MCHID/WXPAY_APPID/WXPAY_SERIAL_NO` 非空、`WXPAY_API_V3_KEY` 为 32 字节、`WXPAY_PRIVATE_KEY_PATH` 非空、`WXPAY_NOTIFY_URL` 以 `https://` 开头。

## 3. 实现要点

### 3.1 请求签名与应答验签（`WxPayCrypto` / `WeChatPayService`）

- 商户请求：`Authorization: WECHATPAY2-SHA256-RSA2048 mchid="..",nonce_str="..",signature="..",timestamp="..",serial_no=".."`，签名串为 `METHOD\nURL路径(含查询串)\n时间戳\n随机串\n请求体\n`，`SHA256withRSA` + 商户私钥，Base64 编码。
- 应答验签：解析 `Wechatpay-Timestamp` / `Wechatpay-Nonce` / `Wechatpay-Signature` / `Wechatpay-Serial`，签名串 `timestamp\nnonce\nbody\n`，按 `serial` 匹配平台证书公钥验签；签名不匹配抛 `WECHAT`。无响应体的 204（关单）跳过。
- 平台证书：`/v3/certificates` 返回的 `encrypt_certificate.ciphertext` 使用 APIv3 密钥 `AES-256-GCM`（12 字节 nonce、AAD=`associated_data`）解密为 PEM 证书，按序列号缓存 12 小时；回调/应答遇到未知序列号时限频（≥60s）强制刷新以支持平台证书轮换。
- 时钟与重放：回调时间戳与服务器时间偏差超过 **±300 秒**直接拒绝；回调签名头缺失、时间戳非法、密文或签名被篡改均拒绝。

### 3.2 支付主流程

```
小程序                 后端 PayController/PayService               微信支付 APIv3
  │ POST /api/order/{id}/pay                                         │
  │────────────────────▶ 查订单(CREATED)+合法支付单复用              │
  │                      POST /v3/pay/transactions/jsapi ───────────▶│
  │                      ◀── {prepay_id}（应答验签）─────────────────│
  │                      落库 pay_record.prepay_id                    │
  │ ◀── {payNo, mock:false, prepay:{appId,timeStamp,nonceStr,package,signType:RSA,paySign}} │
  │ uni.requestPayment(prepay 参数)                                   │
  │─────────────────────────────────────────────────────────────────▶│ 用户支付
  │                      POST /api/pay/notify ◀──────────────────────│ 异步通知（签名头+密文资源）
  │                      verifyNotify：验签→时间戳→AES-GCM 解密        │
  │                      service.notify(payNo,true,transactionId)     │
  │                      （pay_record SUCCESS、订单 CREATED→PAID、库存 RESERVED→CONSUMED，幂等）│
  │ ◀── 200 {"code":"SUCCESS","message":"成功"}（失败返回 500 {"code":"FAIL"} 触发微信重试）│
  │ GET /api/order/{id}/pay-status 轮询确认已支付                     │
```

- 调起参数签名：`appId\ntimeStamp\nnonceStr\npackage\n`（`package = prepay_id=<id>`），`paySign` 为商户私钥 `SHA256withRSA`。
- 重复点击支付：复用 `PAYING/CREATED` 支付单，若已存 `prepay_id` 则重新生成本地调起参数（`repayParams`），不再重复下单；若历史上无 `prepay_id` 则重新调用 JSAPI 下单并回填。
- 会员 `openid` 由后端按登录身份查 `member.openid` 获取，不从请求参数读取。
- 金额换算为分（`BigDecimal.movePointRight(2).setScale(0, HALF_UP).longValueExact()`），币种 `CNY`。
- 下单失败或渠道异常时事务回滚（不留下 `pay_record`），向客户端返回 `50002`。

### 3.3 退款流程

- 管理端调用 `POST /api/admin/order/{id}/refund`。微信退款先在短事务写入 `REQUESTED` 和退款单号，会员申请获批时沿用申请单号。领取任务后在事务外调用渠道，提交结果时重新锁订单并检查退款单号与在途状态。
  - 渠道返回 `SUCCESS`：立即 `markRefundSuccess`（未发货 `PAID` 订单释放库存并置 `CANCELLED`）；
  - 渠道返回 `PROCESSING`：退款单置 `PROCESSING`，等待 `POST /api/pay/refund-notify` 通知；
  - 如果应答超时，保留 `REQUESTED` 并在任务到期后查原单。只有尚未受理且明确查无记录时才用原号重提。回调若先完成，迟到的处理中应答不能覆盖成功状态。
- `POST /api/pay/refund-notify` 验签解密后核对支付单和退款单。`SUCCESS` 执行退款成功处理。`CLOSED` 置 `FAILED`。`ABNORMAL` 保持 `PROCESSING` 并通知人工核对，禁止另开退款单。
- 主动取消和超时关单都先锁订单。微信查单返回 `SUCCESS` 时核对商户、AppID、单号、金额和交易号，补记付款并拒绝取消。查到 `NOTPAY` 时请求关单，确认关单成功或查到 `CLOSED` 才释放库存。结果不明时保留预留库存。超时任务每 30 秒扫描一次，逐单提交，并对已到 `next_check` 的在途微信支付主动查单。
- 已取消订单收到成功通知时，支付记录和 `SYSTEM` 退款任务在同一个事务内提交，不再动库存。任务每分钟扫描，每次最多 20 笔。领取时更新 `next_check`，首次等待 60 秒，定时任务调用失败后延后 5 分钟。参阅[微信支付退款开发指引](https://pay.wechatpay.cn/doc/v3/merchant/4013071031)。
- 生产部署前把两个回调地址的示例域名替换为实际域名。上线前可用下列只读查询筛查旧版本已取消、已收款且缺少退款记录的订单。逐笔核对微信商户平台的交易与退款结果，避免重复退款。

```sql
SELECT o.order_no, p.pay_no, p.transaction_no, p.amount
FROM order_master o JOIN pay_record p ON p.order_id = o.id
LEFT JOIN refund_record r ON r.order_id = o.id
WHERE o.status = 'CANCELLED' AND p.channel = 'WECHAT'
  AND p.status = 'SUCCESS' AND r.order_id IS NULL;
```

### 3.4 微信登录（`WeChatApi`）

- `GET {wx.api-base}/sns/jscode2session?appid=&secret=&js_code=&grant_type=authorization_code`；成功解析 `openid/session_key/unionid`，`errcode!=0` 记录告警并抛 `50002`（不输出带 secret 的 URL）；缺 `openid/session_key` 抛 `10002`；上游网络/5xx 统一 `50002`。
- 小程序侧：开发环境 `VITE_LOCAL_LOGIN=true` 用 `code=local` 走本地模拟登录；测试/生产环境由 `uni.login({provider:'weixin'})` 获取 code，`request.ts` 不传本地 code。

### 3.5 小程序支付分支

`miniapp/src/pages/order/detail.vue`：`POST /api/order/{id}/pay` 返回 `mock=true` 走原模拟回调；`mock=false` 时用 `res.prepay` 调 `uni.requestPayment({provider:'wxpay', timeStamp, nonceStr, package, signType:'RSA', paySign})`，成功后轮询 `GET /api/order/{id}/pay-status`（最多约 10 秒）等待微信异步回调入账。订单列表 `pages/order/list.vue` 使用 `cursor=<上一页最后一条 id>` 加载更多（阶段十一深分页优化落地）。

## 4. 本地自动化验证

### 4.1 单元/集成测试（无需真实商户，`mvn -f backend/pom.xml test`）

- `mall-trade` 的 `WeChatPayServiceTest` 使用 JDK 的 `keytool` 和 `KeyPairGenerator` 在 JUnit 临时目录生成测试证书和密钥，通过本地 `HttpServer` 模拟微信 APIv3。仓库无需保存 PEM 文件。
  1. JSAPI 下单：请求头签名被桩服务验签通过、请求体金额（分）/币种/openid/notify_url 正确、调起参数 `paySign` 可用商户公钥验签；
  2. 复用 `prepay_id` 的 `repayParams` 签名验证；
  3. 交易回调（`TRANSACTION.SUCCESS`）与退款回调（`REFUND.SUCCESS`）验签 + AES-GCM 解密解析（含小写 serial 归一化）；
  4. 篡改报文、过期时间戳（-600s）、未知平台证书序列号、缺签名头均被拒绝；
  5. 退款（PROCESSING 受理 + 请求体字段）、查单、关单（204）端到端；
  6. 未配置本地平台证书时自动 `GET /v3/certificates` 下载并用 APIv3 密钥解密证书后完成应答验签；
  7. 应答签名被篡改（错误私钥签名）→ 抛 `WECHAT 应答签名校验失败`；
  8. 构造配置缺失/APIv3 密钥长度错误/非 https 回调 → `IllegalStateException` 列出缺失项。
- `mall-auth` `WeChatApiTest`（5 项，JDK `HttpServer` 桩）：成功解析、`errcode` 映射 `50002` 且不泄漏 secret、缺字段 `10002`、上游 500 映射 `50002`、空白配置拒绝启动。
- `mall-boot` `ProdGuardTest`（5 项）：新增「真实渠道配置不完整」被拒绝（`WX_APPID`/`WX_SECRET`/`WXPAY_MCHID`/`WXPAY_API_V3_KEY`/`WXPAY_PRIVATE_KEY_PATH`/`WXPAY_NOTIFY_URL`）。

### 4.2 生产配置演练（本地隔离实例，2026-12-16）

- 缺少 `WXPAY_PRIVATE_KEY_PATH` / `WXPAY_NOTIFY_URL` 的 prod 启动 → `exit=1`，输出：
  `- 生产真实微信支付必须配置 WXPAY_PRIVATE_KEY_PATH（商户 API 证书私钥文件）` / `- WXPAY_NOTIFY_URL 必须为 https 公网回调地址`。
- 填齐合规配置（独立强口令 MySQL 用户 + 带密码独立 Redis 16380 + 测试自签证书挂载 + 占位商户参数 + `WXPAY_API_BASE` 指向未监听端口模拟渠道不可达）后启动成功，启动日志显示 `已从本地加载微信支付平台证书 1 张`：
  - 业务端口 18090：`/actuator/health`、`/actuator/prometheus`、`/actuator/env`、`/v3/api-docs`、`/swagger-ui/index.html` 全部 404；管理端口 18092 仅 `health`、`prometheus` 200；
  - `POST /api/auth/login {"code":"local"}` → `{"code":50002,"message":"微信服务暂时不可用"}`；
  - `POST /api/pay/notify`（模拟 JSON，无签名头）→ HTTP 500 `{"code":"FAIL","message":"微信支付回调缺少报文或签名头"}`；
  - 伪造签名头（旧时间戳）→ HTTP 500 `{"code":"FAIL","message":"微信支付回调时间戳超出允许范围"}`；
  - `POST /api/pay/refund-notify`（空报文）→ HTTP 500 `{"code":"FAIL","message":"微信支付回调缺少报文或签名头"}`；
  - 持会员令牌调用 `POST /api/order/{id}/pay` → `502 {"code":50002,"message":"微信支付服务暂时不可用"}`（渠道不可达，不返回模拟支付参数，订单保持 `CREATED`，`pay_record` 无新增记录——事务回滚生效）；
  - 演练后已停止隔离实例与 Redis、删除临时 MySQL 用户 `mall_prod`、取消演练订单。

## 5. 真实商户联调清单（上线前由具备商户资质的运维/开发执行）

1. **商户与小程序准备**：微信支付商户平台开通 JSAPI 支付并关联小程序 AppID；下载商户 API 证书得到 `apiclient_key.pem` 与证书序列号；设置 32 字节 APIv3 密钥；配置并验证回调域名（须 HTTPS、ICP 备案，与请求域名一致）。
2. **配置注入**：将 `apiclient_key.pem` 放入 `deploy/secrets/`（可选同目录放微信平台证书 `platform_cert.pem`，不放置时首次调用自动下载）；在 `deploy/.env.prod` 填 `WXPAY_*`（含 `WXPAY_PRIVATE_KEY_PATH=/app/secrets/apiclient_key.pem`、`WXPAY_NOTIFY_URL=https://<域名>/api/pay/notify`、`WXPAY_REFUND_NOTIFY_URL=https://<域名>/api/pay/refund-notify`）。
3. **启动与自检**：`SPRING_PROFILES_ACTIVE=prod` 启动，确认 `ProdGuard` 通过、管理端口健康；`curl` 确认业务端口 `/actuator/*` 404；查看启动日志 `已从本地加载微信支付平台证书 N 张`（或首次下单时 `微信支付平台证书已刷新`）。
4. **登录联调**：真机体验版 `uni.login` → `POST /api/auth/login` 返回会员 token，日志无 `errcode` 告警（不再出现 `40013 invalid appid`）。
5. **下单支付联调**：体验版下单 → `POST /api/order/{id}/pay` 返回 `mock=false` 与 `prepay`（含 `paySign`）→ 真机 `uni.requestPayment` 唤起微信收银台 → 支付 0.01 元/测试订单 → 微信回调 `/api/pay/notify` 返回 200 `SUCCESS` → 订单变 `PAID`、`biz-events.log` 记录 `order_status`/`stock_change`、`pay_record.transaction_no` 为微信支付单号；重复回调幂等。
6. **退款联调**：管理端整单退款 → 若受理 `PROCESSING` 等待退款回调 `/api/pay/refund-notify`（200 `SUCCESS`）→ 退款单 `SUCCESS`，未发货订单释放库存并 `CANCELLED`；在微信商户平台核对退款状态与金额（分）。
7. **异常与对账**：关闭订单/超时关单（可调用 `close`）验证渠道状态；核对商户平台账单与 `pay_record`（`pay_no`、`transaction_no`、金额）一致；确认生产日志中不出现商户私钥/APIv3 密钥/AppSecret（`PayController` 与 `WeChatPayService` 仅记录 URL 与状态码）。
8. **回归**：真实渠道联调通过后，将 `docs/acceptance.md` 中「真实微信登录/支付 V3」由「演示通过」更新为「真实通过」，并记录联调日期、商户号后四位与环境。

## 6. 已知限制

- 尚未用真实商户号、真实 AppSecret 与真实微信支付后台完成联调；当前所有「真实渠道」结论均来自自签证书 + 本地桩服务器的自动化测试与占位配置的生产配置演练。
- 退款补偿扫描 `REQUESTED` 和 `PROCESSING`。`ABNORMAL` 与多次未能确认结果的退款需要核对商户平台，不得直接换号重试。
- 未实现微信支付账单下载/对账文件解析与平台证书自动定时轮换任务（当前为首次按需下载 + 未知序列号限频刷新 + 12 小时缓存）。
- `wechatpay-java` 官方 SDK 未引入，签名/验签/解密为自行实现并用自签证书单测覆盖；如后续对合规审计有要求可替换为官方 SDK，接口层 `WxPayService` 保持不变。
