# 阶段验收 · 2026-12-14

> 本文归档各阶段的验收结果，包含后续已经修复的问题和旧版测试数量。当前状态以[最新测试报告](verification.md)和[交易流程](trade-flow.md)为准。

## 阶段一　工程与环境

| 检查项 | 本地结果 |
|---|---|
| 后端 | Java 17、Maven 3.9.4。Spring Boot 3.5.16 七模块成功打包。ApiContractTest 的正常响应、错误参数和业务冲突 3 项测试均通过。业务模块目前为空，编译时空 JAR 警告符合预期 |
| 存储连接 | 独立 MySQL 8.4.9 与 Redis 7.4.11，未使用系统 MySQL 服务。仅监听本机 |
| V1 | 初次用 3.5.11 单独运行 V1 空迁移，历史表 success=1 |
| HTTP | /actuator/health 返回 UP，/swagger-ui/index.html 和 /v3/api-docs 均为 HTTP 200 |
| 管理端 | npm run build 类型检查与 Vite 构建通过。开发代理 /actuator/health 返回 UP |
| 微信端 | dev:mp-weixin 和 build:mp-weixin 构建成功。app.json 有 7 个页面与 3 个 tab。使用 admin-web 的 vue-tsc 检查 miniapp/tsconfig.json 通过 |
| 容器 | 已通过 Compose Spec JSON Schema 校验及 Docker Compose v5.8.1 config 解析。本机未安装 Docker 引擎，未运行容器、未验证 Dockerfile 构建 |
| 真机 | 未配置真实 AppID，未做微信开发者工具交互或真机预览 |

## 阶段二　数据库

- 空库 mall_empty 完整执行 V1、V2，已安装 V1 的 secondhand_mall 升级到 V2。两库迁移历史均成功，切换至 3.5.16 后在已有 V2 库复验启动，健康检查均为 UP。共 24 张业务表和 Flyway 历史表。
- 空库迁移后 product 计数为 0。开发数据单独执行多次。临时修改服装标题后再次运行，确认修改保留，随后恢复示例标题。
- dev/verify-db.ps1 共 10 项通过。检查 2 个会员、8 条 ISBN、16 个关联 SKU、6 件服装、每个 ISBN 两种品相。重复 SKU、重复 item_code、重复订单行预留被唯一约束拒绝，可售与锁定库存均拒绝负数。事务结束后测试订单数为 0。
- 数据库验证限定在数据完整性。下单并发、支付幂等和退款均待后续业务阶段实现。

## 复验

按 README 启动并构建前端。运行 `./dev/verify-app.ps1 -Api http://127.0.0.1:18081` 复查 HTTP 和前端产物。执行 dev/fixtures/demo.sql 后运行 dev/verify-db.ps1。本机使用 -Port 13306。启动后再次检查 Flyway 历史表及服务健康状态。

```sql
SELECT version, script, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT b.isbn, s.grade, s.stock_qty, s.locked_qty
FROM book_product b JOIN book_sku s ON b.product_id=s.product_id AND b.isbn=s.isbn
ORDER BY b.isbn, s.grade;
```

## 阶段三　会员、收货地址与后台权限

2026-12-14 完成本地开发。详细条件与复验命令见 [阶段三说明](stage3.md)。

| 范围 | 结果 |
|---|---|
| Maven | 七模块 clean package 成功，公共响应测试 3 项通过 |
| 数据 | 独立库从空库执行 V1、V2、V4，原演示库从 V2 增量升级至 V4。Flyway 对 MySQL 8.4 发出尚未测试的兼容性提示，实际迁移通过 |
| 登录 | 模拟登录、首次注册、稳定身份、个人资料更新、匿名 401、无效 JWT 401、登录第 11 次 429 均通过 |
| 地址 | 创建、查询、修改、默认切换、删除、并发切换、默认回补、四类跨账号访问拒绝通过 |
| 管理端 | 管理员和运营角色可查会员，普通会员与运营越权操作返回 403，停用、恢复、旧令牌失效和退出通过 |
| 小程序请求层 | 编译产物连接本机后端，5 个过期读取共用一次登录，过期写入不重发。管理代理登录、会员查询、退出通过 |
| 前端 | 两端类型检查与构建通过，微信端开发版和发行版各 8 个页面，发行版未带本机 18081 地址 |
| 接口文档 | OpenAPI 具备 Bearer 安全定义和受保护接口声明。未手工点击 Swagger 授权按钮 |
| 部署 | Compose config 校验通过。未运行 Docker 引擎，未使用真实微信凭据，未做微信开发者工具或浏览器逐页交互测试 |

## 阶段四~六　商品 / 交易 / 回收（2026-12-16 补验收）

验收环境：本机隔离库（MySQL 13306 / Redis 16379 / 后端 18081），WX_MOCK=true，会员走本地稳定身份，管理端 local-admin。Maven 七模块 clean package 通过（ApiContractTest 3 项、PricingRuleEngineTest、mall-ai 12 项单测全部通过）。前端 admin-web（vue-tsc + vite build）与 miniapp（build:mp-weixin）构建通过。

### 阶段四 · 商品中心（V5）

| 检查项 | 本地结果 |
|---|---|
| 分类树 | 两级树（图书/服装及子类）返回正确 |
| 列表 | 分页 page/size 边界收敛（<1 取 1，>50 取 20），keyword 搜索与 categoryId 筛选正确 |
| 双模板详情 | BOOK 返回 book 扩展 + SKU 品相库存；CLOTHING 返回单品属性与 itemCode |
| 首页聚合 | categories/hot/newest 正常（demo 14 个商品） |
| 缺口确认 | `/api/product/search` 独立端点与价格区间/品相筛选排序未实现（keyword 并入 /api/product/list） |

### 阶段五 · 交易闭环（V6）

| 检查项 | 本地结果 |
|---|---|
| 购物车 | 图书按 SKU、服装单件加购、重复加购累加（ON DUPLICATE KEY）、勾选合计、删除通过 |
| 下单 | 金额以库内价核算、订单行与地址快照完整；UNIQUE(member_id,request_key) 数据库约束存在 |
| 支付 | mock 发起支付返回 prepay 参数、回调转 PAID、回调幂等重放无副作用、矛盾回调不回退终态 |
| 超时关单 | OrderExpiryJob 实测：expires_at 置为过去后 35 秒内订单转 CLOSING、库存释放、支付单关闭 |
| 主动取消 | CREATED→CANCELLED 释放库存，重复取消返回 20001 |
| 退款 | 整单退款 SUCCESS、订单转 CANCELLED、图书库存退回可售、refund_record 落库 |
| 库存核销 | 全部正确：sku1 2→1（成交消耗）、sku2 退款释放回 1、sku3 取消不动库存、服装 demo-C05 转 SOLD |
| 管理端 | 订单列表、PAID 限定发货（含退款冻结条件）、确认收货后 COMPLETED |

### 阶段六 · 回收（V7）

| 检查项 | 本地结果 |
|---|---|
| 创建回收单 | ISBN 主数据回显书名/作者、定价引擎预估价（BOOK 6.60 / CLOTHING 6.00）、mock 遗留系统返回 LEGACY- 前缀降级单号 |
| 质检→结算 | 质检定价（actual_grade + deal_price）→ 完成质检 PRICED → 用户确认 → SETTLED 状态机无跳跃 |
| 入账审计 | PASS 路径余额入账 8.00、balance_log 双写（change_type/balance_after/ref_no） |
| 入库联动 | 同 ISBN 二次回收累加库存（GOOD 品相 1→2）通过；服装 DRAFT/PENDING 草稿路径未单独实测 |

### 缺陷（2026-12-16 当日修复并复验）

1. **高 · 回收结算静默失败 — 已修复**：`inspect` 的 `inspectionResult` 强制 PASS/FAIL 枚举（非枚举返回 10001）；`settle` 对非法终态抛 50001 中止结算。复验：自由文本"成色良好"被拒，PASS 全链路结算入账 17.00。
2. **中 · 购物车部分更新失败 — 已修复**：`UpdateReq.quantity` 改 Integer，支持 selected/quantity 单独更新（至少一项，空 body 10001）；服装数量恒为 1。复验：仅传 selected 成功、服装改量 2 拒绝、图书改量生效。
3. **低 · requestKey 幂等回显不可达 — 已修复**：`place` 幂等检查前置 + `replayHash` 重算一致性校验 + DuplicateKeyException 回查回显。复验：下单后同键重放回显原单（note=已存在相同请求的订单）。

### 修复后补充验收（2026-12-16）

| 检查项 | 本地结果 |
|---|---|
| 搜索端点 | GET /api/product/search 匿名可用：关键词必填、价格区间（图书取最低 SKU 价口径）、品相筛选（限图书且有可售库存）、排序 newest/price_asc/price_desc；缺关键词、非法 sort/grade、区间倒置均 10001 |
| 图片上传 | POST /api/file/upload 需登录：PNG 120x120 上传成功返回 32 位随机 resourceId 与宽高；GET /api/file/{id} 匿名读回（Content-Type + 30 天 Cache-Control）；伪造 JPEG（magic bytes 判别）与 50x50 小图拒绝；未登录 10002；非法资源 ID 10001、不存在 10004 |
| EXIF 剥离 | 上传带 tEXt 元数据块（模拟相机信息）的 PNG，服务端重编码后不含该块 |
| 并发下单 | 8 路并发同 requestKey 实测：数据库仅 1 张订单；响应 1 成功 + 6 回显原单 + 1 竞态窗口业务冲突（事务回滚，同键重试可幂等拿单）；UNIQUE(member_id,request_key) + 幂等回显 + 事务回滚三重兜底 |

结论：阶段四~六验收完成，3 项缺陷当日修复并复验通过；原未完成项（search 独立端点、file/upload、并发下单实测、超时回滚实测）全部补齐。

## 阶段七　AI 基础设施

2026-12-16 完成开发。Flyway 独立库从 V7 增量升级至 V8 成功（ai_provider_config 启用与能力列、ai_call_log.mock、prompt_template.active、ai_daily_budget 表）。

| 范围 | 结果 |
|---|---|
| Maven | 七模块 clean package 成功；公共响应测试 3 项、mall-ai 单元测试 12 项（Schema 校验 5、模板渲染 4、mock 客户端 3）全部通过 |
| 运行 | 本地以 AI_MOCK=true 启动（端口 18082），健康检查 UP，Flyway 应用 V8 |
| 演示链路 | `/api/admin/ai/test/chat` 普通对话返回 mock 回显；json=true 按 DEMO_SCHEMA 返回结构化 JSON 并通过校验 |
| 调用日志 | ai_call_log 完整落库，mock=true 标记正确；`/stats/scene`、`/stats/daily`、`/calls` 查询正确（2 次调用、成功率 100%、成本 0） |
| 日预算 | 设置 2026-12-16 CNY 100.5 成功，预占 0；超限拒绝路径未实测（需真实计费路径，无 Key 时仅记录模拟结果） |
| Prompt 模板 | 创建、版本激活、列表查询通过；渲染变量缺失抛业务异常由单测覆盖 |
| 未测项 | ai.mock=false 真实 Key 调用与成本计费、日预算并发超限、容器实机运行、敏感词命中拦截（词表默认空） |

## 阶段七回归（2026-12-16，阶段八启动前）

| 检查项 | 本地结果 |
|---|---|
| 构建与单测 | Maven 七模块 clean package 成功；mall-ai 单测 20 项（原 12 项 + mock 默认值/低置信钩子、ISBN 工具、图片预处理 8 项）全部通过 |
| 演示链路 | AI_MOCK=true 下 `/api/admin/ai/test/chat` 普通对话回显、json=true 结构化输出通过 |
| 调用日志 | ai_call_log 落库 mock=true；/calls、/stats/scene 正确；管线场景日志自动带 task_id |
| Prompt 模板 | 创建 v1/v2、重复版本冲突 20001、更新、激活 v2 后仅 v2 active、按场景过滤通过；未登录 10002；渲染变量缺失抛业务异常由单测覆盖 |
| 日预算（真实计费路径） | 另起临时实例 AI_MOCK=false + 临时测试供应商（验证后已清理）：预算设为 0.0001 后调用返回 50003「AI 日预算已用尽」，reserved 保持 0；恢复预算后上游不可达按设计重试 3 次，记录 mock=false 失败日志（网络超时），返回 50004 |
| 未测项 | 真实 LLM Key 联调、容器实机运行仍待验证（无 Key，仅记录模拟/失败结果） |

## 阶段八　AI 商品数据处理管线（2026-12-16）

Flyway 本地从 V8 增量升级到 V9 成功：ai_task 增加 steps_json/error_message/lease_owner/lease_until/version/started_at/finished_at 与领取索引；新增 ai_source_draft、category_attr_dict、attr_synonym、ai_mock_ocr_rule；种子 Prompt 模板 2 条（CATEGORY_CLASSIFY/classify、CLOTHING_ATTR_EXTRACT/extract）、属性字典 25 项、同义词 19 条。Maven clean package 成功（全量单测 33 项通过），admin-web vue-tsc + vite build 通过。

| 检查项 | 本地结果 |
|---|---|
| 图书 mock 全流程 | 上传图片 → GOODS_BOOK_PIPELINE：任务创建接口 134ms 返回 PENDING（异步不阻塞），后台执行 5 步全部 OK；产出 product#30（DRAFT/BOOK/小说 id=3）、book_product、book_sku（GOOD，库存 0 草稿不造库存）、book_isbn_master（AI_PIPELINE/PENDING） |
| 同 ISBN 去重 | 同 ISBN 不同 sourceKey 二次处理 → REUSED_DRAFT，productId 仍为 30，仅按新品相补建 SKU，book_product 计数保持 1 |
| 已上架只建待审修订 | 9787000000001 命中在售商品 → REVISION_REQUIRED，不新建商品；生成待审记录（reason=EXISTING_ON_SALE_REVISION），PASS 后 pendingReview=false |
| 主数据缺失 REVIEW | 未知 ISBN 9787111111115 → MASTER_DATA_MISSING（断点停在 MASTER_ENRICH）；MODIFY 补录书名/作者/出版社后续跑 SUCCESS，生成草稿 product#33 与主数据 AI_MANUAL/PENDING |
| 品相未知 REVIEW | 未传 selfGrade → GRADE_UNKNOWN；MODIFY grade=NEW 后续跑 SUCCESS 产出 product#34 |
| ISBN-10 文本提取 | 条码为空、文本「ISBN 7-0000-0012-0」→ 校验位验证并转 ISBN-13 9787000000124，命中本地主数据并复用草稿 #34 |
| 多候选近似匹配 | 文本含两个合法 ISBN → NEAR_MATCH（候选清单进入 reviewData）；人工确认 isbn 后续跑 REUSED_DRAFT #30 |
| 服装 mock 全流程 | GOODS_CLOTHING_PIPELINE 4 步 OK：LLM 输出 藏青/纯棉 → 标准化为 深蓝/棉，7 字段置信度 0.92；产出 product#31（DRAFT/UNIQUE/外套 id=6）与 clothing_item（item_code=AI17974100762982919，PENDING） |
| 服装重跑复用 | 同来源 rerun 生成 inputVersion=2 → REUSED_DRAFT，productId 与 item_code 不变，itemCodeReallocated=false |
| 低置信 REVIEW | 输入 mockLowConfidenceFields=[color]（mock 钩子）→ color 置信度 0.35 → REVIEW LOW_CONFIDENCE（lowConfidenceFields=[color]）出现在待审列表；人工 MODIFY color=藏青 → 字典归一为 深蓝，从 CONFIDENCE_CHECK 断点续跑 → SUCCESS，产出 product#32 |
| 失败自动重试 | mock OCR failTimes=1：第 1 次执行 ISBN_EXTRACT FAILED，自动重新入队后第 2 次全链路 OK（retryCount=2，steps_json 保留两次尝试明细） |
| 失败终态与手动重跑 | failTimes 持续失败：两次尝试后 FAILED 终态（error=「mock OCR 模拟失败」，finished_at 写入）；置零规则后手动 rerun → 新输入版本 v2 SUCCESS 复用草稿 #30，旧任务保持 FAILED；对 PROCESSING 任务 rerun 返回 20001 |
| 过期租约回收 | 人工写入死执行者租约（PROCESSING + lease 过期）→ 定时回收重新入队并执行至 SUCCESS（retryCount=2） |
| 步骤明细与断点 | 每步写入 steps_json（step/status/attempt/durationMs），REVIEW 保存 nextStepIndex，续跑只重跑未完成步骤（steps 可见 REVIEW→OK 衔接） |
| 质检 ISBN 一键补录 | POST /api/admin/ai/pipeline/recycle-isbn（QC_BACKFILL）：回收单 #4 明细 #5 回填 isbn=9787000000018/雨后街巷/示例作者；product 总数 19→19，未创建商品与库存 |
| 调用日志完整 | ai_call_log 场景 GOODS_OCR 17 次（含 3 次模拟失败 success=0+error_message）、GOODS_BOOK_CATEGORY 14 次、GOODS_CLOTHING_ATTR 3 次，均 mock=1 且 task_id 关联对应任务 |
| 管理端入口 | POST /api/file/upload 允许 ADMIN/OPERATOR；admin-web 新增 AI 管线页（上传+发起、任务列表/步骤与输出详情、重跑、REVIEW 修正提交、质检 ISBN 补录），构建通过；属性字典/同义词维护接口通过 |

已知限制：CloudOcrClient 为真实云 OCR 签名骨架（无凭证时返回 AI_FAILED），未做真实云 OCR 联调；多模态 LLM 真实图片输入未联调（mock 走 chatJson 属性提取）；admin-web 新页面未做浏览器逐项点击验收（接口已实测、构建通过）；AI 管线草稿 SKU 库存为 0，需入库/上架流程补货。

结论：阶段八验收通过，图书/服装双管线、去重、置信度 REVIEW、失败重试与终态、断点续跑、调用日志与管理端入口均达标。

## 阶段十二　真实渠道接入落地与多实例上线准备（2026-12-16）

> 目标：把阶段十一标记为「演示通过」的渠道与多实例项推进到**代码与本地自动化验证通过**；真实商户凭据联调、Docker 实机部署仍需预发/生产环境执行，保持如实标注。详细说明见 [`docs/wxpay-v3.md`](wxpay-v3.md)。

Flyway 本地从 V12 增量升级到 V13 成功（`V13__scheduled_job_lock.sql`，仅新增 `scheduled_job_lock` 表，未改写 V1~V12）。`mvn -f backend/pom.xml clean package` 成功，全量单测 **86 项**全部通过：mall-ai 44、mall-recycle 17、mall-boot 12（`ApiContractTest` 3 + `ProdGuardTest` 5 + `JobLockTest` 4）、mall-trade 8（`WeChatPayServiceTest`）、mall-auth 5（`WeChatApiTest`）。`admin-web` 未改前端逻辑（沿用阶段十一构建）；`miniapp` `build:mp-weixin:test` 与 `build:mp-weixin:prod` 均编译通过。

| 交付项 | 本地验证结果 |
|---|---|
| 微信支付 V3 真实实现（JSAPI 下单、调起参数签名、应答/回调验签、AES-256-GCM 解密、平台证书下载缓存与轮换、查单/关单/退款） | 新增 `WxPayCrypto`（SHA256-RSA 签名/验签、`WECHATPAY2-SHA256-RSA2048` 请求头、JSAPI `paySign`、AES-256-GCM 解密、PKCS#8 私钥/PEM 证书解析），重写 `WeChatPayService`（`@ConditionalOnProperty(wxpay.mock=false)`）：`prepay` JSAPI 下单并签名调起参数、`repayParams` 复用 `prepay_id`、`verifyNotify` 验签 + ±300s 时间戳防重放 + 解密交易/退款事件、`refund` 申请退款、`queryTradeState`、`close`；应答带签名头时按 `Wechatpay-Serial` 匹配平台证书验签，未知序列号限频强制刷新（60s），证书缓存 12h；未配置本地平台证书时自动 `GET /v3/certificates` 下载解密。`WeChatPayServiceTest` 8 项使用自签测试证书（`src/test/resources/wxpay/`，README 注明仅测试）与本地 `HttpServer` 模拟微信 APIv3 **全部通过** |
| 支付/回调/退款业务接线 | `PayService.pay` 查询会员 `openid`、生成订单描述、落库 `prepay_id`，重复支付复用支付单并重新签名调起参数；`PayController` 真实模式 `/api/pay/notify` 接收原始报文 + 签名头，验签解密后调用 `PayService.notify`，按微信要求返回 200 `{"code":"SUCCESS"}` / 500 `{"code":"FAIL"}`（非成功交易状态仅回执不改订单）；新增 `/api/pay/refund-notify`（已加入 `AuthConfig.PUBLIC_PATHS`）；`RefundService` 真实模式调用渠道退款，`SUCCESS` 立即完成、`PROCESSING` 置处理中等待退款回调，`handleNotify` 按 `REFUND.SUCCESS/CLOSED/ABNORMAL` 推进终态并幂等；`MockWxPayService` 保持原模拟行为并通过回归 |
| 微信登录链路加固 | `WeChatApi` 支持 `wx.api-base`（默认 `https://api.weixin.qq.com`，可指向本地桩联调）；`WeChatApiTest` 5 项（JDK `HttpServer` 桩）验证请求参数（appid/secret/js_code/grant_type）、成功解析 openid/session_key/unionid、`errcode=40029` 映射 `50002` 且不泄漏 secret、缺字段 `10002`、上游 500 映射 `50002`、空凭据启动拒绝 |
| 生产配置守卫扩展 + prod 演练 | `ProdGuard` 新增：`wx.mock=false` 要求 `WX_APPID/WX_SECRET` 非空；`wxpay.mock=false` 要求 `WXPAY_MCHID/WXPAY_APPID/WXPAY_SERIAL_NO` 非空、`WXPAY_API_V3_KEY` 32 字节、`WXPAY_PRIVATE_KEY_PATH` 非空、`WXPAY_NOTIFY_URL` 为 `https://`；`ProdGuardTest` 5 项通过。本地隔离实例演练：缺新字段启动 `exit=1` 并列出 `WXPAY_PRIVATE_KEY_PATH`/`WXPAY_NOTIFY_URL` 违规；填齐合规配置（临时强口令 MySQL 用户 `mall_prod` + 独立带密码 Redis 16380 + 测试自签证书 + `WXPAY_API_BASE` 指向未监听端口）启动成功并日志 `已从本地加载微信支付平台证书 1 张`；18090 上 actuator/swagger 全 404、18092 仅 health/prometheus 200；本地模拟登录 `50002`；`/api/pay/notify` 模拟 JSON 无签名头 → 500 `{"code":"FAIL","message":"微信支付回调缺少报文或签名头"}`、伪造签名旧时间戳 → 500 `FAIL 时间戳超出允许范围`；`/api/pay/refund-notify` 空报文 → 500 FAIL；会员令牌调用 `POST /api/order/75612/pay` → `502 {"code":50002,"message":"微信支付服务暂时不可用"}`（渠道不可达明确报错、不返回模拟参数，事务回滚 `pay_record` 无新增、订单保持 CREATED 后已取消）。演练后已停止实例/Redis 并 `DROP USER mall_prod` |
| 定时任务多实例互斥（不引入新中间件） | Flyway V13 新增 `scheduled_job_lock(job_name PK, owner, locked_at, locked_until, updated_at, KEY idx_sjl_until)`；`mall-common` 新增 `JobLock` 接口与 `JdbcJobLock`（条件 UPDATE 抢占过期锁或续租 → 影响 0 行时 INSERT，主键冲突即被占用；`unlock` 仅释放 owner 匹配的锁并置过去时间立即失效）；`PricingJobs` 三个任务（租约 2h）、`CacheInvalidator.retryPending`（60s）、`OrderExpiryJob`（30s）接入，未获锁时记录日志并跳过、`finally` 释放；`JobLockTest` 4 项（H2 MySQL 模式真实执行 SQL）验证互斥、释放后抢占、租约过期抢占、旧持有者不能误释放新锁、同实例续租、不同任务互不干扰；应用启动自动应用 V13（`flyway_schema_history version=13 success=1`），本地运行可见 `scheduled_job_lock` 中 `cache-invalidation-retry`、`order-expiry` 行由本机 owner 持锁并释放（`locked_until` 为过去时间） |
| 告警通道配置 | 新增 `deploy/alertmanager.yml`（按 `alertname/severity` 分组，critical 重复 1h/其余 4h，Webhook 占位 `http://host.docker.internal:5001/alert/webhook`，含静默/抑制示例注释）；`deploy/prometheus.yml` 的 `alertmanagers` 指向 `alertmanager:9093`；`docker-compose.prod.yml` 的 `monitor` profile 新增 `alertmanager` 服务（`prom/alertmanager:v0.27.0`，仅绑定 `127.0.0.1:9093`，配置只读挂载，`alertmanager_data` 卷）；`docker compose --env-file deploy/.env.prod.example -f deploy/docker-compose.prod.yml config -q` 通过。真实通知网关未接入，标注「配置就绪、演示通过」 |
| 小程序真实支付与游标分页落地 | `miniapp/src/pages/order/detail.vue`：`mock=true` 保持原模拟回调；`mock=false` 使用后端 `prepay` 参数调 `uni.requestPayment({provider:'wxpay',...})`，成功后轮询 `/api/order/{id}/pay-status`（最多约 10 秒）再刷新订单；`miniapp/src/pages/order/list.vue`：每页 20 条，首屏 `/api/order?size=20[&status=]`，加载更多 `/api/order?size=20&page=1&cursor=<最后一条id>[&status=]`，切换状态重置游标；test/prod 构建均 `Build complete`（真机与真实支付需真实凭据联调） |
| 本地回归（mock 全流程） | 新包重启本地 18081 后：会员 mock 登录 → 加购（商品 1/SKU 1）→ 下单 75611 → 首次支付返回 `mock=true` 与 `prepay.package=prepay_id=mock_P...` → 二次支付复用同一 `payNo` 且重新生成调起参数 → 模拟回调订单 `PAID`、`pay-status paid=true` → 管理端整单退款 `SUCCESS`、订单 `CANCELLED`、库存恢复（sku 1 stock 2/locked 0）、`biz-events.log` 记录 `order_status`/`stock_change`（RESERVE/CONSUME/RETURN）、`cache_invalidation_event` 新增 DONE 行；`scheduled_job_lock` 行随任务调度写入 |

已知限制与说明：

1. **真实商户凭据未联调**：`docs/wxpay-v3.md` §5 的 8 步真实联调（真实商户号/APIv3 密钥/商户私钥/AppSecret、真实支付与退款、对账）尚未执行；当前结论基于自签证书单测（8 项）与占位商户号 + 不可达 API 地址的生产配置演练。`docs/acceptance.md` 与 `docs/next-stage.md` 仍将「真实渠道联调」标记为待办。
2. **Docker 守护进程仍未启动**：本机 Docker daemon 不可用；`deploy/Dockerfile`、`docker-compose.prod.yml`（新增 `alertmanager`、`secrets` 只读挂载、`WXPAY_*` 环境变量）仅通过 `docker compose config -q` 离线校验，未实际构建镜像/启动容器/运行 Alertmanager 与 Grafana 告警通知。
3. **告警通知通道**：`deploy/alertmanager.yml` 的 Webhook 为占位地址，未接真实企业微信/钉钉/飞书网关；规则已随附但真实告警触发与通知链未验证。
4. **微信支付实现边界**：未引入官方 `wechatpay-java` SDK（自行实现签名/验签/解密并用自签证书单测覆盖）；退款 `PROCESSING` 依赖退款回调，未实现退款查询轮询补偿任务；未实现账单下载/自动对账与平台证书定时轮换任务（当前按需下载 + 未知序列号限频刷新 + 12h 缓存）；未在真实微信环境验证回调重试语义（本地按官方文档返回 200 SUCCESS/500 FAIL）。
5. **定时任务锁**：依赖节点 NTP 时钟同步；租约无自动续租（pricing 任务 2h、缓存补偿 60s、超时关单 30s），若单个任务执行超过租约可能出现并发，需要调大租约或后续增加心跳续租；`scheduled_job_lock` 保留历史行（每任务一行）不影响正确性；`OrderExpiryJob` 即使并发执行也因关单为条件更新保持幂等。
6. **小程序**：真实支付分支与 `cursor` 加载更多仅通过 test/prod 构建验证，未在微信开发者工具/真机与真实商户环境下点测；`uni.requestPayment` 需在真实小程序环境由真实 `paySign` 唤起。
7. **本地库最终状态**（供下阶段参考）：`product` 28、`member` 2、`order_master` 37（新增 75611 已退款取消、75612 生产演练已取消）、`refund_record` 2（均 SUCCESS）、`cache_invalidation_event` 5（DONE）、`scheduled_job_lock` 2 行（`cache-invalidation-retry`、`order-expiry`，本地调度自动维护）；`flyway` 最新 version=13。本地 `logs/prod/` 为演练实例日志（已 gitignore）；`.local/prod-secrets/` 为测试自签证书夹具（已 gitignore）；临时 MySQL 用户 `mall_prod` 已删除、独立 Redis 16380 已停止、prod 演练实例与网关端口已关闭；本地 18081 运行阶段十二最终 jar。测试夹具 `backend/mall-trade/src/test/resources/wxpay/*.pem` 为随机自签测试证书，不含任何真实商户信息。

结论：阶段十二本地可验证范围全部完成——微信支付 V3 真实实现与微信登录适配器通过自签证书/桩服务器自动化测试，生产守卫扩展并经隔离 prod 实例演练（缺配置拒绝启动、真实模式拒绝模拟回调与模拟支付、渠道不可达明确报错且事务回滚），定时任务数据库租约锁落地（V13 + H2 单测 + 本地运行验证），Alertmanager 配置与 compose 监控 profile 就绪，小程序真实支付分支与游标分页代码落地并通过构建；真实商户联调、Docker 实机部署、真实告警通道通知仍为下一阶段（预发/生产环境）待办项，已如实标注。

下一阶段见 [开发接续计划](next-stage.md)。

## 阶段九　AI 内容生成与人工审核工作台（2026-12-16）

Flyway 本地从 V9 增量升级到 V10 成功（`V10__ai_content_review.sql`）：product 增加 description、pending_title/pending_desc/pending_attrs、content_version、pending_hash、approved_content_version、approved_hash、published_content_version、inbound_status/inbound_confirmed_at（回填已上架与回收来源为 CONFIRMED）；ai_review_task 支持 review_type（PIPELINE/CONTENT/MANUAL）、product_id、content_version、ai_snapshot、final_snapshot、final_hash、duration_ms、decided_at、invalidated；ai_call_log 增加 prompt_version；prompt_template 增加 gray_ratio；种子 5 条 few-shot 模板（goods_title × GOODS_TITLE_BOOK/CLOTHING、goods_desc × GOODS_DESC_BOOK/CLOTHING、goods_attr_fill × GOODS_ATTR_FILL，均含 2 正例 + 1 反例，以「事实数据：{{facts}}」结尾）。Maven clean package 成功，全量单测 **41 项**全部通过（mall-ai 28 项，新增 ContentValidatorTest 7 项与 MockLlmClient 内容场景测试；mall-recycle 10；ApiContractTest 3）；admin-web `vue-tsc --noEmit && vite build` 通过。

| 验收项 | 本地实测结果 |
|---|---|
| 批量生成（3 图书 + 3 服装） | `POST /api/admin/ai/content/batch-generate {productIds:[30..34]}` 返回 total=5 queued=5 failed=0，逐条独立任务（ai_task GOODS_CONTENT_GENERATE，task#20~24）全部 SUCCESS；服装 #35（缺 color/material，`mockLowConfidenceFields:[color]`）单独 `POST /generate`（task#25）SUCCESS |
| 内容生成质量与约束 | 图书标题形如「九成新｜海边的旧书店｜拾光文艺出版社」（≤30 字）、描述 150~250 字且含「瑕疵披露：待补充」「笔记与附件情况：待补充（以实物核验为准）」；服装标题「优衣库 外套 深蓝 棉 M码 八成新」、描述如实披露「袖口轻微磨损」；缺失属性写「待补充」；所有生成标题/描述经 ContentValidator 字数校验（过短人工修正会被 10001 拦截并提示当前字数） |
| 属性补全阈值 | #35 缺失 color/material：GOODS_ATTR_FILL 输出 material=羊毛(0.86) 填入候选，color=0.55 低于 0.7 留空并写入 lowConfidenceFields=[color]、candidates/evidence 一并进入审核工作台；title/desc 模板版本分别记录 GOODS_TITLE_CLOTHING@v1、GOODS_DESC_CLOTHING@v1、GOODS_ATTR_FILL@v1 |
| pending 隔离 | 生成与审核（含 MODIFY）期间 product.title / description / clothing_item 的 kind、brand、color、material、size 全部保持原值；仅写 pending_* 与批准字段；发布事务内才覆盖正式字段 |
| 审核工作台：两类来源 | `GET /api/admin/ai/review/workbench?source=CONTENT` 列出 6 条 AI 内容待审（reviewType=CONTENT，含 ai 快照、original、diffs、confidence、lowConfidenceFields、unverifiedClaims、templateVersions）；`source=PIPELINE` 仍可列出阶段八低置信 REVIEW（reviewType=PIPELINE）；人工重新编辑后出现 reviewType=MANUAL 待审行 |
| 审核三种操作与记录 | PASS（#8 商品30）、MODIFY（#9 商品31 修正 title+desc；#13 商品35 修正 attrs.color=黑色；#14 商品33 删除赠品句；#16 商品30 修订标题）、REJECT（#11 商品32；#18 商品32 灰度版）均在 ai_review_task 记录 result、corrected_data、final_snapshot、final_hash、reviewer_id=1、decided_at、duration_ms；批准后 pending_hash=approved_hash、approved_content_version=content_version，正式字段未变 |
| 未核实主张拦截 | 带 `mockClaim=附赠限量版书签一枚` 重新生成商品33 → 待审快照 unverifiedClaims=[GIFT「特别说明：附赠限量版书签一枚」、EDITION「限量版」]；PASS 审核返回 10001「存在未核实信息，不能通过：…（赠品「…」、版本「…」）」；人工编辑商品32 写入「随衣附赠原厂防尘袋一个」→ PASS 同样被拦截并指明「赠品「随衣附赠原厂防尘袋一个」」；MODIFY 删除该句后通过并成功发布，发布前 verifyClaims 再次校验未核实材质/赠品/奖项/版本/笔记 |
| 旧版审核失效 | 商品33/34 重新生成后 content_version 1→2，原待审 #10/#12 置 invalidated=1；对旧 #10 提交 PASS 返回 20001「旧版审核已失效…」（重新构建后错误消息透出具体原因）；人工编辑/重新生成同样使旧待审与旧批准失效；同一审核重复提交返回 20001 |
| 发布前置校验 | 未入库确认发布 #30/#31/#35 → 10001「来源尚未入库确认…」；未审核 pending 发布（已上架商品30 新版本 v2）→ 10001「当前内容版本 v2 尚未通过审核或批准已失效，不得发布」；驳回后 #32 入库确认后发布 → 10001「当前内容版本 v1 尚未通过审核或批准已失效（驳回/修改后需重新提交审核），不得发布」；#35 服装瑕疵未披露 → 10001「服装瑕疵未披露，不得发布」；覆盖图书无有效库存/价格≤0、服装材质缺失/单品非 IN_STOCK 等分支 |
| 入库确认与幂等 | 图书 #30 `POST /publish/30/inbound {skuId:54,quantity:2}` → inventory_event(PUBLISH_INBOUND, productId, RECEIVE, +2) 1 条、book_sku#54 stock_qty 0→2、inbound_status=CONFIRMED；重复确认 20001「该商品已入库确认，不可重复入库」；服装 #31/#32/#33/#34/#35 确认后 clothing_item PENDING→IN_STOCK、各写 1 条 inventory_event |
| 发布与商城可见 | #30 → PUBLISHED：ON_SALE，正式字段覆盖为已审标题「九成新｜海边的旧书店｜拾光文艺出版社」与描述，GET /api/product/30 返回 description，`/api/product/list`、`/api/product/search?keyword=海边`、`/api/product/home` 均可见；#31 发布为「优衣库 深蓝棉外套 M码 八成新 袖口轻微磨损」、#34「全新｜灯下漫笔｜拾光文艺出版社」、#33「八成新｜手工补录的旧书｜测试出版社」、#32 修正后「八成新｜优衣库 深蓝棉外套 M码」；发布后清 Redis `mall:cache:home`、`mall:cache:detail:{id}` |
| 重复发布与不重复入库 | #30 重复发布 → 20001「商品已上架，无新的已审内容可发布（重复发布不会重复入库）」；#30 上架后重新生成 v2 → MODIFY 标题 → 发布返回 action=CONTENT_REVISED（published_content_version 1→2），book_sku#54 库存仍 2、inventory_event 仍 1 条、product 行数不变、ai_task PRODUCT:30 增加为 v2；商城详情标题同步更新为「九成新｜海边的旧书店｜林间 著」 |
| 识别/生成重跑 | 同商品再次生成产生新 input_version（任务保留历史），不新建商品、不新增库存事件；阶段八识别重跑的 ai_source_draft 复用逻辑保持不变 |
| 审核统计 | `GET /api/admin/ai/review/stats`：审核通过率=(PASS+MODIFY)/decided、人工修正率=MODIFY/decided、AI 建议采纳率=字段级一致数/可比字段数（title、desc、attrs.*）、平均审核耗时=已出结论记录 duration_ms 均值，仅统计未失效记录；实测 decided=15（PASS 4 / MODIFY 9 / REJECT 2）、通过率 0.8667、人工修正率 0.6000、采纳率 0.6154（8/13 字段）、平均耗时约 34.7s，与库内聚合一致，接口同时返回口径 formulas |
| 模板 few-shot 与对比 | 种子模板均含正例1、正例2、反例（禁止）三段；创建 GOODS_TITLE_BOOK v2 后 `POST /api/admin/ai/content/compare {productId:34,scene:GOODS_TITLE_BOOK,versionA:1,versionB:2}` 返回 a/b 的 promptVersion（@v1 / @v2）、输出、ok、violations、durationMs 与 identicalOutput；不存在版本返回 10004 |
| 模板灰度与调用日志 | `POST /api/admin/ai/prompts/11/gray {ratio:1.0}` 设置非生效版本灰度成功，对生效版本设灰度返回 10001；再建 GOODS_TITLE_CLOTHING v2 灰度 1.0 → 生成商品32 时 pending 模板版本为 GOODS_TITLE_CLOTHING@v2(gray)，ai_call_log.prompt_version 记录 `GOODS_TITLE_CLOTHING@v2(gray)`（另有 `@v2(compare)` 对比调用记录），`GET /api/admin/ai/calls/prompt-versions` 聚合正确；验证后灰度已复位为 0 |
| 鉴权 | 未携带令牌访问 /api/admin/ai/review/stats、/api/admin/ai/content/tasks 返回 401 + 10002 |
| 展示端 | 小程序 `pages/goods/detail.vue` 商品详情新增「商品描述」区块展示正式 description（type 增加 description）；admin-web 新增「内容审核」标签页（ContentWorkbench.vue：批量生成与任务列表、待审工作台与统计、原文/AI 建议差异对照、未核实主张与低置信字段提示、标题/描述/属性编辑、通过/修改通过/驳回/人工修改送审、入库确认与发布上架、状态查看、模板对比与灰度设置），构建通过 |

已知限制与说明：
1. AI_MOCK=true 下 MockLlmClient 对同一场景按事实确定性生成，模板对比接口两版输出相同（identicalOutput=true），仅 promptVersion 与调用日志不同；真实 LLM 接入后才会体现文案差异。
2. 未核实主张在「审核通过/修改通过」与「发布」两处双重拦截；若需保留卖点须先核实主数据（如 book_isbn_master.data_status=VERIFIED 或结构化字段/版次备注），否则只能 MODIFY 删除或改写。
3. 服装入库确认只完成 PENDING→IN_STOCK 与库存事件登记，未单独校验瑕疵披露；瑕疵缺失在发布事务被拦截（如商品35 实测），需先补全 flaw_desc 后重新审核发布。
4. 错误消息现在透出 BusinessException 的具体原因（此前统一为「请求参数不正确」/「业务状态冲突」），错误码与 HTTP 状态保持不变。
5. admin-web 新页面未做浏览器逐项点击验收（接口已逐项实测、vue-tsc 与 vite build 通过）；真实 LLM Key 联调、真实云 OCR、容器实机运行仍待后续验证。

结论：阶段九验收通过，内容生成（标题/描述/属性补全 + few-shot 模板 + 灰度与对比）、待审隔离、人工审核工作台三种结论与统计、发布上架校验与幂等不重复入库均达标；商城可见，小程序详情页已展示生成后的正式标题与描述。

## 阶段十　AI 智能定价系统（2026-12-16）

Flyway 本地从 V10 增量升级到 V11 成功（`V11__pricing_engine.sql`，仅结构迁移与策略/模板种子，不改写 V1~V10）：`price_factor_snapshot` 增加商品类型/单品编码/品相/类目/ISBN/现价/成本数量/90 天成交样本与均价/`cold_start` 及索引；新表 `price_cost_batch`（成本批次）、`price_cost_issue`（FIFO 出库分摊明细）、`price_adjust_task`（调价单，`UNIQUE(business_date, pricing_key)`）、`pricing_report`（策略周报存档）、`pricing_policy`（单行可配置策略，默认 `auto_enabled=0`、`backtest_passed=0`）；`price_change_log` 增加 `pricing_object/item_code/adjust_task_id/business_date`；`recycle_item` 增加 `product_id/sku_id/item_code/priced_at`；`prompt_template` 种子 `price_anomaly@v1`（SCENE=PRICE_ANOMALY，2 正例+1 反例）与 `price_report@v1`（SCENE=PRICE_REPORT）。独立演示数据 `dev/pricing-demo.sql`（不进入 Flyway，可重复执行，构造 8 个 DEMO-P10-% 商品与 28 笔 DEMO10-% 正常成交），一键验收脚本 `dev/pricing-verify.py`，演示手册 `docs/pricing-demo.md`。

Maven clean package 成功，全量单测 **64 项**全部通过（mall-ai 44 项 = 原 28 + `PricingEngineTest` 13 + `PricingAnomalyServiceTest` 3；mall-recycle 17 项 = 原 10 + `RecycleLinkPolicyTest` 7；mall-boot `ApiContractTest` 3 项）；`dev/pricing-verify.py` 端到端 **PASS 53 / FAIL 0**；admin-web `vue-tsc --noEmit && vite build` 通过（新增「智能定价」标签页 `PricingWorkbench.vue` + `PricingExplain.vue`）。

| 验收标准 | 本地实测结果 |
|---|---|
| 每日快照任务执行成功、因子完整 | 定时任务 `@Scheduled`（02:00 快照 / 02:30 建议单 / 周一 03:00 周报）与手动 `POST /api/admin/pricing/snapshot` 均走同一服务；实测当日快照 `objects=34, coldStart=33, ruleObjects=1`，`price_factor_snapshot` 行含库存量、库龄天数（150/10/20/1/5/3/5 天等）、近 30/90 天销量（热销 11/11、统计 3/17）、同 ISBN/同类目 90 天净成交均价与样本数（统计 17 笔均价 102.65）、回收成本（剩余批次加权：80/75/107/100/82/50）、市场参考价（Mock 行情 × 系数）、`cold_start` 标记；上一业务日快照亦可按 `businessDate` 生成供回收联动读取 |
| 滞销场景自动降价且幅度符合阶梯规则 | 滞销书（成本 80+履约 5，基准 106.25，库龄 150 天）库龄超 90 天后满 2 档 ×0.90 → 试算 95.63（-4.37%）；库龄单元测试覆盖 90 天不折、119 天 1 档 0.95、120 天 2 档 0.90、210 天 4 档 0.80、400 天触底 0.60；显式启用后 100.00→95.63 生效并写 RULE 日志 |
| 热销场景上浮 ≤10% | 热销书（近 30 天 11 笔 ≥ 2×5 阈值）L1 基准 106.25×1.10=116.88，被「热销上调另限 10%」压至 116.87（`limitedBy=HOT_UP_LIMIT`，涨幅 10.00%）；单元测试另验证热销最高上浮 10% 封顶 |
| 调幅平滑约束生效 | 每日累计限幅 15%：积压书规则价 68.75 相对现价 90 触及下限 → 76.50（-15.00%，`DAILY_DOWN_LIMIT`）；偏差挂起书展示建议被压至 115.00（`DAILY_UP_LIMIT`）；单测覆盖当日开盘价下界（dayOpenPrice 100 时下界 85.00）与热销当日上限 10% |
| 统计层样本不足回退纯规则（cold_start） | L2 最少样本 12：滞销 0、热销 11、服装 1 均 `coldStart=true`、`l2.applied=false`、`l2.source=RULE`、L1 定价；统计样本书 17 笔 ≥12 → P25/P50/P75=96/104/110，L1 100×0.5+P50 104×0.5=102.00（`L2_BLEND`）；单测覆盖 L2 底价冲突转人工；回测：前 60 天训练/后 30 天验证，`validationSamples=16, coveredSamples=14, coverage=0.8750, ruleMape=0.0235, modelMape=0.0225, coldStartSamples=11, passed=true` |
| 原价 100、建议 140 即使模型判断正常也必须转人工 | 偏差挂起书（成本 107+5 → 基准 140）确定性价 140 相对现价 100 偏差 40% > 30% → `manual=true, reasonCode=DEVIATION_LIMIT`，试算明细中 L3 `ok=true, anomaly=false`（模型判断正常），调价单状态 `MANUAL_REVIEW`，不会进入试算/自动执行；`POST /run` 实测任务状态 `MANUAL_REVIEW` |
| 同日重跑不重复调价、人工改价不被旧任务覆盖 | 同日重跑 `created=0, refreshed=34`，调价单总数保持 34，价格日志不变；已生效单重复 apply 返回 `20001 调价单已生效，不重复执行（同日不重复调价）`；人工改价统计书 100→99 后对旧单 apply 返回 `20001 价格已发生变化（原价 100.00，当前价 99.00），旧调价单不覆盖当前价，已作废，请重算后再执行`，状态置 `CONFLICT`，价格保持 99.00；再次 `POST /run` 原位 `CONFLICT_RECALC`：原价 99.00、建议 102.00、状态回 `PENDING`；调价单唯一键 `UNIQUE(business_date, pricing_key)` 兜底 |
| 通过回测和人工启用后才允许正常单自动生效 | 默认 `auto_enabled=0, backtest_passed=0`：首次 `POST /run` 仅生成 5 个 PENDING 试算单 + 29 个 MANUAL_REVIEW，实测启用前公开详情价保持原价；回测未通过时 `POST /auto {enabled:true}` 返回 `10001 回测未通过或尚未运行回测，不能开启自动执行（先运行回测）`；回测通过后开启成功，再次 `POST /run` 统计单 99.00→102.00 自动生效（`appliedPrice=102.00`，日志 `trigger_type=MODEL`），已生效单再跑 `SKIPPED` |
| 每次 LLM 调用入 ai_call_log（场景 PRICE_*），周报可生成 | 验收运行后 `ai_call_log`：`PRICE_ANOMALY` 161 次（全部 success=1、`prompt_version=PRICE_ANOMALY@v1`、`mock=1`、`task_id` 为空）、`PRICE_REPORT` 1 次（`PRICE_REPORT@v1`）；`POST /api/admin/pricing/reports` 生成 `pricing_report`（scene=PRICE_REPORT、模板版本 PRICE_REPORT@v1）Markdown 含本周概览/调价执行分析/销售与库存周转/异常与风险/下周建议，列表与详情接口可查；单元测试验证 LLM 超时/输出无效时 `AI_INVALID` 强制转人工（暂停自动执行）、模型输出不含任何价格字段 |
| 调价单三因子贡献明细可解释 | 试算与调价单详情 `explain` 含：`l1`（公式、回收成本、履约成本、成本合计、目标毛利率、基准价、品相系数、库龄天数/档位/系数、热销档位/上浮/系数、L1 价、最低毛利与底价、L1 毛利率与校验）、`l2`（是否生效、冷启动、样本数/阈值、P25/P50/P75、权重、L1 价、加权价、底价冲突、来源）、`l3`（ok/异常/等级/标记/理由/分析/模板版本）、`deterministic`（建议价、来源、偏差与阈值、是否超限）、`smoothing`（当日开盘价、日限幅、热销上限、允许上下界、限幅前价、是否限幅及原因、最终价、变动率、限幅后毛利率与校验）、`flags/manualReasons`；管理端「智能定价」详情与试算页逐项展示 |
| 定价试算接口在 Swagger 可直接演示 | `POST /api/admin/pricing/preview`（`@NeedLogin({"ADMIN","OPERATOR"})`）已注册到 `/v3/api-docs`：含 `requestBody`（`PreviewReq{productId,skuId,mockAnomaly}`）与 `responses`，OpenAPI 同文档覆盖 policy/run/orders/backtest/reports/history 等全部定价接口；实测 8 个演示对象试算三层明细完整且只读（`preview=true, written=false`，不写价、不写日志、不落单） |
| 一物一品服装特殊逻辑 | 服装单品入库一次性出价：`POST /api/admin/pricing/reprice/{productId}` 生成 `trigger_type=REPRICE` 调价单（参考同类历史成交区间 + 品相系数，成本 50+5 → 68.75），同一单品再次调用返回 `created=false`「该单品已做过入库一次性出价，不重复出价」；`PublishService` 服装入库确认 `PENDING→IN_STOCK` 后自动调用一次性出价；执行时仅更新在库单品 `product.sale_price`；滞销后走每日折价 |
| 图书仅更新目标 SKU 并重算商品展示价 | 图书 apply：更新 `book_sku.sale_price`（version+1）并 `product.sale_price=MIN(book_sku.sale_price)`，清 Redis 详情/首页缓存，`GET /api/product/43` 即时返回 95.63，同商品其余 SKU 不受影响 |
| 回收定价规则读取最新销售定价因子联动 | `SalePricingLinkService` 读取上个已完成周期（`business_date < CURDATE()` 的最大业务日）快照按 ISBN/服装类目聚合库存与近 30 天销量：库存 ≥4 且销量 <3 → 系数 ×0.85（积压），库存 <4 且销量 ≥3 → ×1.05（热销），否则 1.0；实测 `link-preview`：热销 ISBN `1.05`（3/11）、积压 ISBN `0.85`（6/0）、滞销 ISBN `1.00`（3/0）；会员下单回收实测预估回收价 6.30 / 5.10 / 服装 6.00（基础 6.00）；`RecycleService.estimateBookPrice/estimateClothingPrice` 与未知 ISBN 分支均乘联动系数；已确认报价冻结：会员 `confirm-accept` 后状态 `USER_CONFIRMED`，`recycle_item.priced_at` 写入时间；`RecycleLinkPolicyTest` 7 项单测（积压、热销、积压但动销好、正常、null、叠加市场系数、阈值可配）通过 |
| 快照加权成本、FIFO 出库分摊与明细 | `RecycleAdminService.inboundBook/inboundClothing` 结算入库回写 `recycle_item.product_id/sku_id/item_code` 并写 `source_type='RECYCLE'` 成本批次；`PayService.consumeInventory` 支付成功后发布 `StockConsumedEvent`，`PricingFactorService.consumeFifo` 按 `inbound_date, id` 升序扣减并写 `price_cost_issue`；实测积压书 50/70 批次 `50.00×6`：下单支付后 `book_sku.stock_qty` 6→5、批次剩余 6→5、`price_cost_issue` 写入 `qty=1, unit_cost=50.00, amount=50.00, order_item_id`，订单 `PAID`；异常仅告警不影响支付 |
| 管理端 | `admin-web` 新增「智能定价」标签页：策略状态与参数编辑、自动开关、回测、快照/建议单、价格试算三层明细、调价单列表与详情（可解释展示、显式启用、异常单采纳/忽略/改价）、价格历史 SVG 曲线与明细表、周报生成/存档查看、人工改价、服装一次性出价；`vue-tsc --noEmit && vite build` 通过 |
| 鉴权 | 未携带令牌访问 `/api/admin/pricing/policy`、`/api/admin/pricing/preview` 返回 401 + 10002；定价管理接口统一 `@NeedLogin({"ADMIN","OPERATOR"})` |

已知限制与说明：

1. 演示环境 `AI_MOCK=true`：`MockLlmClient` 的 `PRICE_ANOMALY` 由事实中的 `mockAnomaly` 或 `costAvailable=false` 触发，`PRICE_REPORT` 按统计事实拼装 Markdown；真实 LLM 接入后无需改动管线与校验（输出 schema、非法/超时转 `AI_INVALID` 已由单测覆盖）。演示注入的异常信号在 `explain.mockAnomaly` 中保持当日粘性，避免同日正常重跑把已转人工的异常单刷新回试算。
2. 历史商品（演示库中非 `DEMO-P10-%` 的旧商品）没有成本批次，每日建议单会转人工 `MISSING_COST`，系统不会臆造成本；回收结算/入库确认后产生的批次将自动补齐其成本依据。
3. `price_change_log.trigger_type=MODEL` 指「统计层（L2）加权价生效」，与 LLM 无关；LLM 永远不直接改价，仅输出异常标记与周报，异常标记只会增加人工复核。
4. 回测通过阈值当前为「覆盖样本>0、覆盖率 ≥50%、统计加权 MAPE ≤ 纯规则 MAPE」，演示数据下覆盖率 0.8750、MAPE 2.25% ≤ 2.35% 通过；阈值在 `PricingOrderService.backtest` 中固定，若后续要可配可迁至策略表。
5. 「每日 02:00 快照 / 02:30 建议单 / 周一 03:00 周报」的 Spring 定时任务已注册（`PricingJobs`），本地验收通过接口等价触发验证，未将系统时间拨至凌晨实测触发；真实定时触发与多实例部署时的任务互斥（如 ShedLock）留待阶段十一部署/运维加固。
6. admin-web 新页面未做浏览器逐项点击验收（接口已逐项实测、构建通过）；`price_factor_snapshot` 的 `current_price`、`market_price` 为快照时点值，当日调价后不回溯更新，次日快照反映新价。
7. 回收联动读取「上个已完成周期」：当日快照需等到次日才成为回收联动依据；演示时需先生成上一业务日快照（或等待定时任务积累历史）。阈值同时存在于 `pricing_policy`（优先）与 `recycle.link.*` 配置（兜底）。

结论：阶段十验收通过。因子快照、三层可解释定价引擎（L1 规则 / L2 统计分位 / L3 仅标记与周报）、试算与调价单执行审计、异常单处理、人工改价保护与冲突重算、回测门禁与自动开关、回收联动与报价冻结、FIFO 成本分摊均按需求落地并通过 64 项单测与 53 项端到端断言；`docs/pricing-demo.md` 提供完整跑通步骤与预期结果对照表。

## 阶段十一　性能优化、监控与部署上线（2026-12-16）

Flyway 本地从 V11 增量升级到 V12 成功（`V12__ops_perf_indexes.sql`，仅新增表 `cache_invalidation_event` 与 7 个二级索引，未改写 V1~V11）。`mvn -f backend/pom.xml clean package` 成功，全量单测 **68 项**全部通过（mall-ai 44、mall-recycle 17、mall-boot 7 = `ApiContractTest` 3 + 新增 `ProdGuardTest` 4）；`admin-web` `vite build` 通过；`miniapp` 测试/生产两套模式构建通过并验证各自注入对应 `VITE_API_BASE_URL`。

逐项验收（详细数据见 `docs/sql-optimization.md`、`docs/benchmark.md`、`docs/backup-drill.md`、`docs/release-checklist.md`）：

| 验收标准 | 本地实测结果 |
|---|---|
| Redis 缓存体系化：缓存清单落地（分类树 10min、详情 5min+变更删除、首页聚合 5min、热销榜 30min），统一 `CacheService` 封装（前缀 `mall:cache:`、随机抖动防雪崩、空值 60s 防穿透） | `CacheService` 统一封装：`orLoad/put/evict/version/bumpVersion/evictAndBump`，key 前缀 `mall:cache:`，TTL 附加 0~10% 随机抖动，空值写 `__NULL__` 60s（实测不存在商品 `/api/product/999999` 两次返回 `10004` 且命中空值缓存）；`ProductService` 分类树 10min、详情 5min、首页 5min、热销榜 30min、列表/搜索 2min（版本号失效）；`PricingOrderService`/`PublishService` 等变更全部走事件失效 |
| 缓存命中率统计接口可见（详情二次请求命中） | `GET /api/admin/ops/cache-stats`（ADMIN/OPERATOR）返回 totals/namespaces/config/hot 与失效事件统计；两次 `GET /api/product/51` 第二次命中（`detail` 命名空间 hits+1）；压测后 `detail: hits=234,374, misses=1, hitRate=1.0`；`/actuator/prometheus` 同步暴露 `mall_cache_hit_ratio{namespace="detail"} 1.0`、`mall_cache_requests_total{namespace,result}` |
| 事务提交后失效详情/列表/首页缓存，持久化待处理事件并重试失败项 | `ProductChangedEvent` + `@TransactionalEventListener(AFTER_COMMIT)` 提交后同步执行 Redis pipeline（DEL home/hot/detail:{id} + INCR `mall:cache:ver:catalog`），回滚不触发；审计事件异步批量写入 `cache_invalidation_event`（DONE/FAILED/PENDING/DEAD）；实测人工改价 51 号商品 19.50→20.50 后 `/api/product/51` 立即返回 20.5，事件 `id=32522 product_id=51 status=DONE attempts=1`；压测中真实发生一次 Redis 不可达产生 **477 条 FAILED**，`@Scheduled` 每 10s 每批 50 条自动补偿，最终全部转为 `DONE attempts=2`（表内 `DONE attempts=1` 31,291 条、`DONE attempts=2` 1,231 条、无 FAILED 残留）；压测暴露并修复 AFTER_COMMIT 内 `REQUIRES_NEW` 与连接池自锁缺陷（改为失效仅用 Redis + 事件落库单线程攒批） |
| 缓存仅供展示，结算重新校验数据库价格与库存 | 下单/支付/退款/库存扣减保持数据库行锁/条件更新与事务（`OrderService`/`PayService`/`RefundService` 未读取缓存）；压测下单 3,594+3,773 笔全部按数据库价格 10.00 结算；缓存清单仅 categories/detail/home/hot/list/search |
| 热点探测：详情接口计数器统计 QPS，超阈值商品 TTL 延长 | `CacheService.HotWindow` 按秒分桶滑动窗口（默认 10s）统计详情 key QPS，阈值 10（`cache.hot.qps-threshold`），超阈值后 TTL 延长到 `hot.ttl-seconds=1800`；`cache-stats` 的 `hot` 列表显示 `detail:51` 等 key 的实时 QPS 与 `hot` 标记；初版 `synchronized` 热点计数在 100 并发下使详情 QPS 降至 10.0k，改 `AtomicLongArray` 后恢复至 12,288 |
| 慢查询配置 `long_query_time=0.5`、日志表输出 | 生产配置 `deploy/mysql/conf.d/slow.cnf`（`slow_query_log=ON`, `long_query_time=0.5`, `log_output=TABLE`）随 `docker-compose.prod.yml` 挂载 `/etc/mysql/conf.d`；本地等价 `SET GLOBAL` 实测写入 `mysql.slow_log`：`SLEEP(0.7)` 记录 `query_time=0.706263` |
| 全量 SQL 审查：商品列表/搜索/订单列表/统计报表 EXPLAIN，输出 `docs/sql-optimization.md`（索引使用、扫描行数、优化结论） | `docs/sql-optimization.md` 覆盖 10+ 条核心 SQL 的 `EXPLAIN ANALYZE` 前后对比（原始输出 `.local/explain-before.txt` / `explain-after*.txt`）：Q5 商品列表覆盖索引 0.037ms；Q6 全文搜索 3.33ms；Q7 价格历史全表扫 5,008 行 7.71ms → 索引 0.249ms；Q8 AI 成本表扫 2,228 行 0.556ms → 索引范围 162 行 0.205ms；Q3/Q4 管理端订单延迟关联 2.86→1.89ms / 11.0→2.1ms；Q1/Q2 会员深分页；Q9 余额流水；Q10 调价单；Q11 商品列表深 offset |
| 补齐二级索引（订单 member+状态、流水 member+时间、调价日志 product+时间等，Flyway V12） | `V12__ops_perf_indexes.sql` 新增 `idx_order_member_status(member_id,status,id)`、`idx_order_status_id(status,id)`、`idx_acl_scene_time(scene,created_at)`、`idx_acl_created(created_at)`、`idx_pat_status_id(status,id)`、`idx_balance_member_time(member_id,created_at,id)`、`idx_pcl_product_sku_time(product_id,sku_id,created_at)`；`flyway_schema_history` version=12 success=1 |
| 深分页优化：游标分页/延迟关联，压测对比前后耗时写进文档 | 会员 `GET /api/order` 新增 `cursor`（keyset：`id<? ORDER BY id DESC LIMIT ?`），`page=102` 与 `cursor=18051` 返回序列完全一致；管理端 `GET /api/admin/order` 改延迟关联并新增 `cursor`（首尾 id 连续性验证通过）。HTTP 压测（20 并发 8s）：会员订单偏移 139.4 QPS / P95 178.48ms → 游标 **5,243.4 QPS / P95 6.24ms（QPS 37.6×，P95 -96.5%）**；管理端偏移（延迟关联）3,057.9 QPS / P95 10.19ms → 游标 **4,527.7 QPS / P95 7.23ms（+48%，-29%）**；数据与 EXPLAIN 见 `docs/sql-optimization.md` §5 与 `docs/benchmark.md` §3.4 |
| logback 按天滚动 | `logback-spring.xml`：`logs/app.log` 按天滚动 `app.%d{yyyy-MM-dd}.log`（14 天、总上限 2GB、启动清理历史），`logs/biz-events.log` 按天滚动 30 天/1GB；`AsyncAppender` 异步写盘（队列 8192、不丢日志）；控制台同步 |
| 业务日志统一 traceId（MDC 过滤器生成、响应头返回） | `TraceIdFilter`（`@Order(HIGHEST_PRECEDENCE)`）：优先沿用合法上游 `X-Trace-Id`（`[A-Za-z0-9_-]{8,64}`），否则生成 16 位 hex；写入 MDC 并在响应头回传；日志 pattern `[traceId=%X{traceId:-}]`。实测 `GET /api/product/51` 带 `X-Trace-Id: trace-p11-cache-check1` 响应头原样回传；下单带 `X-Trace-Id: trace-p11-verify-0001` 时 `logs/app.log` 出现 `[traceId=trace-p11-verify-0001] OrderService - 订单创建成功 orderId=41626 ...`，`logs/biz-events.log` 同步记录同 traceId 的 `stock_change`（RESERVE productId=2098 skuId=2118 orderItemId=8895）、`order_status`（NONE→CREATED）事件 |
| AI 调用/订单状态变更/库存变更/价格变更四类关键事件结构化 JSON 日志 | `BizLogger` → `BIZ_EVENT` logger → `logs/biz-events.log`（仅 JSON 行）：`ai_call`（AiCallLogger 调用线程捕获 taskId/promptVersion，含 scene/provider/model/success/cost/currency/tokens/durationMs/mock）、`order_status`（OrderService 下单 CREATED、取消 CANCELLED、超时关单、PayService 支付成功/失败、AdminTradeController 发货、RefundService 退款、确认收货）、`stock_change`（RESERVE/RELEASE/CONSUME/RETURN/FIFO_ISSUE）、`price_change`（MODEL/MANUAL/REPRICE）。实测日志含 `{"event":"price_change","productId":51,"skuId":71,"oldPrice":"21.00","newPrice":"19.50","trigger":"MANUAL","taskNo":"MANUAL_PRICE"}` 等完整 JSON |
| Actuator + Micrometer 暴露 `/actuator/prometheus` | `micrometer-registry-prometheus` 接入；本地 `http://127.0.0.1:18081/actuator/prometheus` 返回 200；生产仅独立管理端口（`MANAGEMENT_PORT`，默认 8082）暴露 `health,prometheus`；`management.metrics.tags.application=secondhand-mall` |
| 自建业务指标：订单创建 QPS、支付成功率、AI 调用成本（当日累计）、缓存命中率（deploy 给 prometheus.yml + grafana dashboards，compose 可选启动） | `/actuator/prometheus` 实测输出：`mall_orders_total`（Counter 累计，如 8108.0，供 `rate()` 得 QPS）、`mall_pay_success_total`/`mall_pay_failed_total`、`mall_pay_success_rate`（30s×10 桶 5 分钟滚动窗口，实测 1.0）、`mall_ai_cost_today 0.252`、`mall_ai_daily_limit 5.0`、`mall_ai_budget_usage_ratio 0.0504`、`mall_cache_hit_ratio{namespace="detail"} 1.0`、`mall_cache_requests_total{namespace="detail",result="hit"}`；`deploy/prometheus.yml`、`deploy/grafana/provisioning/*`、`deploy/grafana/dashboards/secondhand-mall-overview.json`（10 面板）随附，compose `--profile monitor` 可选启动（Prometheus/Grafana 仅绑定 127.0.0.1） |
| 告警规则文件（支付成功率<95%、AI 成本超日限额 80%、健康检查失败），说明部署方式即可 | `deploy/alert-rules.yml`：`MallPaySuccessRateLow`（`mall_pay_success_rate < 0.95` 持续 2m）、`MallAiCostOverDailyBudget80`（`mall_ai_daily_limit > 0 and cost/limit > 0.8` 持续 5m）、`MallHealthCheckFailed`（`up{job="secondhand-mall"} == 0` 持续 1m），附加 `MallContainerUnhealthy`；`deploy/prometheus.yml` 加载规则文件并预留 `alertmanagers`；部署方式（外置 Alertmanager / 统一监控导入 / Grafana 告警）写入 `docs/release-checklist.md` §1.4（未接真实通知通道，演示通过） |
| 部署与运维方案（`docker-compose.prod.yml`、备份脚本、Dockerfile 优化、小程序环境切换、`release-checklist.md`） | `deploy/docker-compose.prod.yml`（name `secondhand-mall-prod`，`docker compose config -q` 离线校验通过）：mysql 数据卷+慢查询挂载+healthcheck；redis `--requirepass` + AOF + healthcheck；api build `deploy/Dockerfile`、`SPRING_PROFILES_ACTIVE=prod`、expose 8080/8082、healthcheck `127.0.0.1:8082/actuator/health`、`restart: unless-stopped`；backup 容器每日执行 `deploy/backup.sh`（mysqldump+gzip+uploads tar+sha256，保留 7 天，实测 `backup ok: db-20261216-174307.sql.gz (948K)`，过期 9 天假文件被清理，`sha256sum -c` OK）；nginx HTTPS 证书占位 `/etc/nginx/certs/fullchain.pem|privkey.pem`、TLS1.2/1.3、gzip、静态资源 `/usr/share/nginx/html`（`dist` 挂载）+ `/uploads/` + `/api/` 反代、屏蔽 `/actuator/`、`/swagger-ui/`、`/v3/api-docs`；`deploy/Dockerfile` 多阶段（Maven 依赖缓存 + `layertools extract` 4 层 + `eclipse-temurin:17-jre` 非 root）。小程序 `.env.development/.env.test/.env.production` 三套配置与 npm scripts（test/prod）已实测构建注入正确 API 域名。`docs/release-checklist.md` 覆盖小程序审核类目资质/隐私协议/支付商户资质/ICP备案与 request·uploadFile 合法域名、灰度发布步骤、回滚步骤、告警部署 |
| 生产配置拒绝模拟登录、模拟支付、演示接口和默认密钥，管理与监控入口受限 | `ProdGuard` 实测：默认/弱配置启动 exit=1，输出违规清单；注入 mock/演示口令/dev JWT/`metrics,env` 暴露后一次列出 11 条违规并拒绝启动。合规 prod 配置（独立强口令 MySQL 用户 `mall_prod` + 带密码独立 Redis 16380 + prod profile）启动成功：业务端口 18090 上 `/actuator/health`、`/actuator/prometheus`、`/actuator/env`、`/v3/api-docs`、`/swagger-ui/index.html` 全部 **404**；管理端口 18092 仅 `health`、`prometheus` 200（`metrics/env/beans/v3/api-docs` 404）；`POST /api/auth/login {"code":"local"}` → `50002 微信服务暂时不可用`；`POST /api/pay/notify` → `50002`；演示管理员 `local-admin` 登录失败（`10002`）；会员令牌 `POST /api/order/75610/pay` → `502 50002 微信支付 V3 尚未接入真实渠道（商户号 1900000109 / 应用 wxdrill0000000001），生产环境不提供模拟支付`。修复了 prod `ai.mock=false` 下缺少 `MarketPriceService` 实现导致启动失败的问题（新增 `ExternalMarketPriceService`，不模拟行情返回 null） |
| 隔离环境演练备份恢复，覆盖数据库和图片，记录恢复时间及数据损失窗口 | `docs/backup-drill.md`：在隔离库 `secondhand_mall_restore` 恢复 `db-20261216-174307.sql.gz` + `uploads-*.tar.gz`，**耗时约 5 秒（17:43:15→17:43:20）**；逐表行数一致（product 2,029 / order_master 28,824 / price_change_log 5,009 / member 103 / ai_call_log 2,228 / price_factor_snapshot 68）；2 张上传图片 SHA-256 与原目录完全一致；演练后 DROP 隔离库、回收授权、删除恢复目录。RPO ≤ 24h（每日备份），数据损失窗口 = 最近一次成功备份后的写入（需结合支付对账与 `biz-events.log` 补录），记录于备份演练文档 |
| 真实渠道联调、旧系统对账、故障恢复未验证时仅标记演示通过 | 真实微信登录（`WeChatApi` 调 `jscode2session` 实测返回 `errcode=40013 invalid appid`，仅验证链路与错误透出）、微信支付 V3（占位实现明确拒绝）、真实 LLM/OCR Key、真实行情源、旧回收系统/外部书库对账、生产故障恢复均未验证，统一标注「演示通过/未验证」；`docs/acceptance.md`、`docs/release-checklist.md`、`docs/next-stage.md` 均声明 |
| 整体压测报告：核心接口（列表/详情/下单，并发 50/100 两档）QPS、P95、错误率、环境说明、瓶颈分析与结论 | `docs/benchmark.md`（工具 `dev/bench.mjs` 无第三方依赖，等价 wrk 语义；本机无 JMeter/wrk）。错误率全部 0%：**list** 50 并发 QPS 3,334.7→7,502.0（+125%）P95 28.59→14.18ms，100 并发 3,624.7→8,828.8（+144%）P95 65.31→18.40ms；**detail** 50 并发 12,373.7→10,315.8（-17%）P95 7.55→10.05ms，100 并发 12,019.9→12,288.0（+2%）P95 13.18→13.47ms；**order** 50 并发 407.3→354.9（-13%）P95 87.99→107.72ms，100 并发 405.7→367.7（-9%）P95 168.75→189.74ms。瓶颈结论：读路径受单机压测端/序列化限制；下单受数据库写事务与热点 SKU 行锁限制（新增失效 pipeline/结构化日志/审计落库带来约 9~13% QPS 开销，已在报告如实说明）；游标分页与延迟关联收益见上表 |
| 优化必须有前后对比数据，禁止“感觉变快了”式结论 | 所有优化项均有 `EXPLAIN ANALYZE` 前后耗时（`sql-optimization.md`）与 HTTP 压测前后 JSON（`.local/bench/before-*` / `after-*`，`benchmark.md`）；未达预期项（会员订单深分页优化器仍选旧索引、下单 QPS 下降、详情持平）如实记录原因与取舍 |
| 不引入分布式组件（分库分表/微服务/MQ），架构演进方向写 `docs/architecture.md` 演进路线 | 本阶段仅使用单库 MySQL + 单实例 Redis + Spring 事件/定时任务，无新增中间件依赖；`docs/architecture.md` 新增「阶段十一：性能、可观测性与部署拓扑」与「演进路线」8 条方向 |
| 不改写已执行 Flyway 脚本（新增从 V12 起）；不把 `.local`、令牌或密钥加入版本库 | 新增仅 `V12__ops_perf_indexes.sql`；`.gitignore` 追加 `logs/`、`!deploy/.env.prod.example`、`!miniapp/.env.development|.env.test|.env.production`；`deploy/.env.prod.example` 仅占位 `CHANGE_ME_*`，`.local/`（含演练库 root 口令、令牌、备份、压测输出）保持忽略 |

已知限制与说明：

1. **Docker 未实机运行**：本机 Docker 守护进程未启动（`dockerDesktopLinuxEngine` 不可用），`deploy/Dockerfile` 镜像构建、`docker-compose.prod.yml` 全栈启动与容器内备份仅在配置层面离线校验（`docker compose ... config -q` 通过），未实际 `up -d`；Nginx TLS、ACME、健康检查重启策略、Prometheus/Grafana 容器需在有 Docker 的预发环境实跑验证。
2. **真实渠道未联调**：微信登录真实 AppID/Secret 联调、微信支付 V3（JSAPI 下单/签名/回调验签/平台证书/退款/对账）尚未实现（`WeChatPayService` 为占位，调用明确抛 `50002`）；LLM/OCR 真实 Key、真实行情源、旧回收系统/外部书库对账均未验证；prod 演练中的 `WX_*`/`WXPAY_*` 为占位值，启动成功但 `jscode2session` 返回 `40013 invalid appid`。
3. **告警通知未接真实通道**：`deploy/alert-rules.yml` 规则与 Grafana 面板已随附，Alertmanager/通知渠道未部署，属演示通过；`MallContainerUnhealthy` 依赖 cAdvisor 指标（未包含在 compose 中）。
4. **压测口径**：工具为自写 `dev/bench.mjs`（无 JMeter/wrk 环境），客户端与后端/数据库/Redis 同机竞争资源，数据为单机开发机相对对比；`order` 压测在 10s 内真实写入数千笔订单（`order_master` 增长至 62,808 行），基线（before-*）在数据量较小时采集，对 after-order 略不公平，已在 `benchmark.md` 说明。
5. **定时任务多实例互斥**：`PricingJobs`、`CacheInvalidator.retryPending` 为单实例 `@Scheduled`；生产 compose 默认单 `api` 实例可接受，多实例需 ShedLock/数据库锁（写入 `architecture.md` 演进路线与 `next-stage.md`）。
6. **安全补充**：`ProdGuard` 覆盖 mock 开关/演示口令/默认密钥/Swagger/Actuator 暴露，但未校验 `WX_APPID`/`WXPAY_MCHID` 等真实值是否真实有效（由 `WeChatApi`/`WeChatPayService` 构造校验非空）；生产密钥建议由密钥管理注入并定期轮换。
7. **本地演示库最终状态**：阶段十一验收完成后已执行 `dev/perf-cleanup.sql` 清理压测数据（2,000 本 `BENCH-P11-%` 图书、`BENCH-P11-ORDER`、100 个 `bench-%` 会员、`bench-history` 20,000 笔订单及压测下单产生的订单；同时修复清理脚本补充删除 `pay_record`/`refund_record`/`member_status_log`/`recycle_order` 引用），并清空 `cache_invalidation_event`。当前本地库：`product` 28（含 `DEMO-P10-%` 43~50）、`member` 2、`order_master` 35、`ai_call_log` 228、`price_change_log` 8；`.local/bench/` 保留全部改造前后压测原始 JSON（before/after 各 6 份 + 深分页 4 份）与 `.local/explain-*.txt` 执行计划原始输出；`.local/backup` 保留 2 组备份演练产物；演练临时 MySQL 用户 `mall_prod` 已 `DROP USER`，独立 Redis（16380）已停止；`logs/`、`.local/` 均不入库。
8. **日志文件命名**：运行中写 `logs/app.log`，按天滚动生成 `logs/app.yyyy-MM-dd.log`；`biz-events.log` 同理（`biz-events.yyyy-MM-dd.log`）。本地 `logs/` 已在 `.gitignore` 中。

结论：阶段十一验收通过（演示通过）。缓存体系（清单/TTL/抖动/空值/热点/失效事件重试/命中率接口）、V12 索引与深分页（游标 + 延迟关联，均有两档压测与 EXPLAIN 前后数据）、可观测性（traceId 全链路 + 四类结构化事件 + Prometheus 业务指标 + 告警规则/看板配置）、部署运维（多阶段 Dockerfile、生产 compose、备份恢复演练约 5 秒、小程序三环境切换、发布检查单）与生产配置守卫（拒绝模拟能力/演示账号/默认密钥/过度暴露，本地合规 prod 实例实测受限入口与明确报错）均达标；Docker 实机运行、真实微信支付 V3/登录/LLM/OCR、真实告警通道、旧系统对账与生产故障恢复等未验证项已明确标记为演示通过并列入下一阶段。

下一阶段见 [开发接续计划](next-stage.md)。

## 全项目排查与修复（2026-12-16，阶段十二收尾后）

### 排查范围与方法
构建与测试（后端全量 `mvn clean package`、`admin-web` 构建、`miniapp` test/prod 构建）、运行时只读冒烟（18081 真实接口 16 项）、数据库一致性查询、鉴权/SQL 拼接/硬编码密钥/调试输出扫描、生产配置与部署脚本一致性核对（compose/env 模板/ProdGuard/nginx/备份脚本）。

### 发现与处理

| 级别 | 问题 | 处理 |
|---|---|---|
| P1 | **超时关单永久停在 `CLOSING`**：`OrderService.expireOrders` 先把订单置 `CLOSING`，随后 `releaseOrder` 内只执行 `UPDATE ... SET status='CANCELLED' WHERE status='CREATED'`，匹配 0 行；库存已释放、支付单已关闭但订单状态永不进入 `CANCELLED`，用户端显示“关闭中”。本地库已有 4 笔（订单 8/9/10/12） | `releaseOrder` 改为 `WHERE status IN ('CREATED','CLOSING')`；新增 `OrderExpireTest` 2 项（H2 MySQL 模式执行真实 SQL：过期单置 CANCELLED + 库存/预留/支付单/事件校验；未过期单不受影响）；新增 Flyway `V14__repair_stuck_closing_orders.sql`（仅修复无 RESERVED/CONSUMED 预留的 CLOSING 订单，幂等），本地已应用，4 笔全部修正 |
| P1 | **生产 compose 无法注入 AI/OCR 密钥变量**：`api` 容器仅显式传入固定环境变量，而 `ai_provider_config.key_ref` 指向任意环境变量名、`CloudOcrClient` 读取 `AI_OCR_SECRET_ID/KEY`，容器内 `env.getProperty(keyRef)` 恒为空；`AI_PROVIDER/AI_MODEL` 也未透传 | `deploy/docker-compose.prod.yml` 的 `api` 增加 `env_file`（`./.env.prod`，`required: false`）并显式传入 `AI_PROVIDER/AI_MODEL`；`deploy/.env.prod.example` 补充 AI/OCR 配置说明；`docker compose ... config -q` 校验通过 |
| P2 | 版本库卫生：46 个已修改文件 + 117 个未跟踪文件（阶段八~十二成果均未提交）；`.workbuddy/` 未忽略 | `.gitignore` 增加 `.workbuddy/`；建议按阶段提交（未自动提交，等待确认） |
| P2 | 既有已知限制复核：`CloudOcrClient` 仍为 TC3 签名骨架（1 处 TODO）；退款 `PROCESSING` 仅依赖回调，`next_check` 只写不消费，无查询补偿任务；Docker 未实机 | 维持已记录状态，列入阶段十三 |
| P3 | `mall-boot/pom.xml` 声明 MyBatis-Plus 但业务代码 `JdbcTemplate` 41 处、Mapper 0 处；README 开发基线写 Node.js 24，本机 Node 22.23 亦可构建 | 仅记录，不阻塞；后续可移除未用依赖或统一文档 |

### 核查通过项
- **构建**：后端全量构建 BUILD SUCCESS（单测 88 项：原 86 + `OrderExpireTest` 2）；`admin-web` `vue-tsc && vite build` 通过；小程序 test/prod 构建通过；`docker compose ... config -q` 通过。
- **接口冒烟（18081 运行实例，只读）**：列表/搜索/首页/详情 200 `code=0`；`sort=bad` 与 `page=abc` 返回 400 `10001` 不泄漏堆栈；未登录访问 `/api/member/me`、`/api/admin/members`、`/api/admin/ops/cache-stats` 均 401 `10002`；会员 token 访问管理端 403 `10003`；不存在商品 404 `10004`；mock 模式伪造支付回调 404 `10004`；`/actuator/prometheus` 暴露 21 条 `mall_*` 指标。
- **安全扫描**：无敏感文件（pem/key/secrets/.local/logs）被 Git 跟踪或误入未跟踪清单；公开白名单仅登录、商品查询、图片读取、支付/退款回调；管理端控制器均声明 `@NeedLogin`（ADMIN/OPERATOR）；动态 SQL 仅拼接白名单列/排序（`ProductService.search` 排序三选一、`PublishService` 属性列白名单）与绑定参数；无 `v-html/innerHTML/console.log/System.out/printStackTrace`；`ApiExceptionHandler` 不向前端返回堆栈；登录限流 10 次/分钟/IP（Redis INCR+EXPIRE）。
- **数据一致性**：`book_sku` 无负库存或 `locked_qty > stock_qty`；无孤儿 `pay_record`；`refund_record` 均为 SUCCESS；2 笔 `pay_record=SUCCESS` 且订单 `CANCELLED` 均为整单退款订单（预期）；`cache_invalidation_event` 全部 DONE；`scheduled_job_lock` 2 行均已释放（`locked_until` 过期）；`ai_provider_config` 本地为空（mock 模式不需要，真实环境需初始化）。
- **前端**：小程序 `pages.json` 注册 14 页与 `.vue` 文件一一对应，无缺失/未注册；无 `v-html`。

### 结论
排查发现并修复 1 个业务状态机缺陷（P1）与 1 个生产部署环境变量注入缺口（P1），均已完成代码修复、自动化回归与文档/迁移同步；其余为版本库卫生与既有已知限制。真实商户联调、Docker 实机、真实告警网关仍待阶段十三。

---

## 阶段十二补强：小程序页面与性能优化

**问题反馈**：页面效果粗糙、响应慢、功能少、没有商品图示（原页面未渲染任何商品图片，商品 1-14 无图、30-35 共用 344B 占位图、43-50 指向失效路径）。

**已交付**
- 公共层：`request.ts` 增加图片地址补全（`assetUrl`）、公开接口 TTL 缓存、并发去重、失败旧缓存降级与首屏缓存占位；全局设计令牌/骨架屏/空态/双列图卡样式；`GoodsCover` 统一封面组件（实拍图懒加载，无图/失败回退为按类型与种子生成的设计感封面）；tabBar 自绘 81×81 图标。
- 页面：首页（搜索入口/轮播/分类/回收入口/热销与新上架）、分类（左栏分类 + 右栏子分类/商品瀑布流分页）、搜索（热搜/历史/排序/图书品相筛选/空态）、商品详情（主图预览/服务保障/SKU/瑕疵披露/购物车角标/底部购买栏/分享）、购物车（并行加载/乐观更新/售罄态/运费提示）、确认订单（并行加载/选择地址/金额明细/固定提交栏）、订单列表（状态 tab/缩略图/游标加载更多）、订单详情（状态步骤条/金额明细/复制单号）、我的（个人中心/订单快捷入口/购物车角标）、地址（下单选择模式）、回收（列表/创建/详情步骤条/余额流水）。
- 后端：`GET /api/order` 列表批量附带 `items` 摘要与 `itemCount`（向后兼容，单次批量 SQL），新增 `OrderListSummaryTest` 2 项。
- 演示图片：ImageGen 生成 8 张素材并裁剪水印、缩放为 640×640 JPEG（44–133KB），经 `dev/seed-demo-images.py` 上传并绑定到 28 个示例商品，当前 27 个在售商品均有图片（仅本地演示数据，AI 素材非真实商品实拍）。

**验证**
- 后端 `mvn clean install` BUILD SUCCESS，单测 **90 项**全部通过（其中订单列表摘要 2 项为本次新增）。
- `miniapp` 的 `build:mp-weixin:test`、`build:mp-weixin:prod` 均 `Build complete`，`vue-tsc --noEmit` 通过；`dist/build/mp-weixin/app.json` 含 14 页与 3 个 tabBar 图标。
- 临时端口 18082 启动最新 jar 冒烟：`/api/order?size=3` 返回 `itemCount` 与 `items`（标题/图片/数量/类型）；`/api/product/home` 返回新图片地址；图片接口 `200 image/jpeg` 约 40KB。

**未验证/注意**
- 未在微信开发者工具/真机做像素级视觉走查（本机无开发者工具自动化），需导入 `miniapp/dist/build/mp-weixin` 复核观感。
- 用户 IDEA 中运行的 18081 后端为改动前进程，需重启后订单列表才会返回 `items`（前端已兼容缺字段）。
- 演示商品图为 AI 生成素材，正式环境应使用真实商品实拍图。


**图片加载优化（补充）**
- 现象：模拟器/预览时商品图首屏出现较慢。实测后端 `GET /api/file/{id}` 单张 8–43ms、并发 7 张 145ms（40–120KB/张，`Cache-Control: max-age=2592000, public`），瓶颈在图片体积与加载过程观感，而非后端耗时。
- 已做：后端 `GET /api/file/{id}?w=240|320|400|480|640` 按档位等比缩放为 JPEG 缩略图并落盘缓存（`.local/uploads/thumbs/{id}-w{width}.jpg`，原子替换，生成失败回退原图；不传 `w` 或非法档位原样返回原图，旧客户端兼容）；小程序列表卡片默认 `?w=400`（实测 120KB→48KB、82KB→33KB、71KB→30KB，约降 60%，二次命中 4–5ms），详情页仍取原图；`GoodsCover` 在图片加载完成前持续显示兜底封面，`@load` 后 0.24s 淡入，减少“白块等待”观感。
- 验证：`mvn -f backend/pom.xml clean install` 成功（90 项单测通过）；`vue-tsc --noEmit` 通过；`dev:mp-weixin` 监听重编 `dist/dev/mp-weixin` 已含 `thumbUrl`；18082 临时实例实测 `w=400` 生成 400×400、30–48KB，`w=999` 回退原图，并发响应正常。测完已停止 18082，18081 仍 `UP`。
- 注意：缩略图接口需用户在 IDEA 重启 18081 后生效（未重启时旧后端忽略 `?w=`，仍返回原图，不影响显示）。若真机预览：18081 当前绑定 `127.0.0.1`（IDEA 运行配置 `SERVER_ADDRESS=127.0.0.1`），手机无法访问，需改为 `0.0.0.0` 并把 `miniapp/.env.development.local` 的 `VITE_API_BASE_URL` 改成电脑局域网 IP；若仅模拟器，建议检查系统代理/微信开发者工具「不校验合法域名」设置。

## 阶段十二补强：管理端回收质检审核工作台

- 背景：回收链路中管理端只提供了 `inspect/complete/settle` 接口，`admin-web` 无对应界面，回收单只能靠手工调用接口推进；同时回收接口返回的是 JDBC 原始 `snake_case` 字段，小程序回收页按 `camelCase` 取值导致单号、预估价、成交价等字段显示为空。
- 已交付：
  - `admin-web/src/RecycleWorkbench.vue` + `App.vue` 新增「回收审核」tab：按状态分组（待质检/待用户确认/待结算/已结算/已拒绝/全部）列出回收单及件数、预估合计、成交合计；选中后查看明细（图书书名/ISBN/作者、服装品类/品牌/描述/图片、自评品相、预估价、质检状态）；待质检状态下逐条录入实际品相、成交价、质检结论（PASS/FAIL）、瑕疵说明并保存，全部明细已质检后可「完成质检并生成报价」；待结算单据弹出确认后「结算入账」；每件明细可查「行情联动参考」（`link-preview`）。
  - 后端 `RecycleAdminController` 新增 `GET /api/admin/recycle/orders?status=`（状态分组 `PENDING_QC/PRICED/USER_CONFIRMED/SETTLED/USER_REJECTED`，返回件数/预估合计/成交合计）与 `GET /api/admin/recycle/{orderId}`（单据+明细）；`RecycleAdminService` 质检校验加固：明细必须归属该单、成交价不得为负、PASS 必须有成交价、FAIL 允许无成交价、完成质检前必须所有明细已有结论；瑕疵说明写入新列 `recycle_item.flaw_desc`（新增迁移 `V15__recycle_item_flaw_desc.sql`）；`RecycleService` 列表/详情与 `BalanceService` 流水统一经 `Json.camel` 输出 camelCase（小程序回收页字段恢复正常），用户端回收详情增加瑕疵说明展示。
- 验证：后端 `mvn -f backend/pom.xml clean install` BUILD SUCCESS，单测 **93 项**通过（新增 `RecycleAdminAuditTest` 3 项：分组汇总与详情、质检校验/瑕疵落库/完成质检前置、跨单明细拒绝）；`admin-web` 的 `npm run build`（`vue-tsc --noEmit && vite build`）通过；`vue-tsc --noEmit`（小程序）通过；18082 临时实例冒烟：`orders?status=PENDING_QC` 返回订单 4（itemCount=1, estimateTotal=6.0）、`orders` 全部 5 单汇总正确、`detail/4` 返回 camelCase 明细、`link-preview` 返回系数 0.85，临时回收单完成 `inspect(PASS, 9.5, 瑕疵)` → `complete` → `PRICED`，PASS 缺成交价返回 `10001`，测试数据已清理；用户端 `/api/recycle/order/4` 已返回 `orderNo`/`estimatePrice` 等 camelCase 字段。
- 未验证/注意：管理端界面未在浏览器做像素级走查；IDEA 中 18081 需重新构建并重启才会加载新接口与 Flyway V15 迁移；`admin-web` 开发服务需重启/刷新后才会出现「回收审核」tab。回收规则表 `recycle_price_rule` 仍为空（预估价使用默认基础价 20 与行情系数 1），小程序提交前的试算接口尚未实现。

## 阶段十二补强：管理端界面可读性与按钮交互优化

- 反馈：智能定价页术语过多（MAPE/L1/L2/回测门禁/冷启动/因子快照等）、一屏堆叠 9 个区块，管理员难以理解；操作按钮加载态全页联动、结果提示在页面最底部看不到、按钮点击反馈弱；全局样式存在 `b`/`p` 元素级选择器污染（数字与强调文字带色块、段落变红）。
- 已交付：
  - `admin-web/src/PricingWorkbench.vue` 重构：顶部一句话状态卡说明「自动调价是否开启、当前会发生什么」；关键指标改为中文名+解释（准确度验收/估价平均误差/样本覆盖率/行情调节系数），技术指标与名词解释折叠到「查看验收明细与名词说明」；自动任务改为 2 步流程卡（汇总数据 → 生成建议），日期/模拟异常放入高级选项；调价建议按业务状态（待确认/需人工处理/已生效/已忽略/已失效）展示，原因码全部中文化，L1/L2 改称规则价/历史成交参考；试算、价格变动历史、人工改价/服装入库定价、定价策略参数（按成本利润/幅度保护/库龄热销/历史成交/市场回收/品相分组并逐项说明）、每周经营报告全部收进「更多工具」折叠区；改价、开关自动调价、采纳/忽略建议等操作统一二次确认弹窗；操作结果改为右上角可关闭提示条（Toast）。
  - 按钮交互：各操作使用独立 `busyKey`，仅被点击按钮显示旋转加载态与「xx中…」，其他按钮禁用但不全部转圈；统一按钮 hover/active（下沉+缩放）/focus-visible/disabled 反馈。
  - `admin-web/src/App.vue`：顶部导航改为品牌色分段式 tab（当前项白底高亮），每个工作台增加标题与一句话说明；清理全局 `b`、`p`、`section` 等元素选择器污染，把插画 `b` 样式限定在 `.books b`；Element Plus 按钮补充 hover/active/focus/disabled 过渡。
- 验证：`admin-web` 的 `npm run build`（`vue-tsc --noEmit && vite build`）通过；15173 开发服务经内置浏览器登录 `local-admin` 实测：登录页、智能定价首屏、关闭自动调价确认弹窗、调价建议明细（#203）与更多工具折叠区均正常渲染；修复 AI 检查意见在未发现异常时误用警示底色。
- 未验证/注意：其他 tab（AI 商品录入、内容审核、回收审核）本次仅继承统一导航/按钮/基础样式，页面内文案仍偏技术化；智能定价只在约 923px 宽度下做了目视检查，未做多分辨率截图对比。

### 回收审核「保存质检」点击无反应修复

- 原因：回收审核详情原为 10 列宽表格（`min-width:1020px`），在 923px 视口下最后的「质检状态」「操作（保存质检/联动参考）」列被挤出到横向滚动条之外，按钮不在可视区；且保存后整单重载会把横向滚动位置复位、提示只显示在页面顶部，看起来像点击无效。后端 `POST /api/admin/recycle/{orderId}/item/{itemId}/inspect` 实测正常（临时单返回 code=0）。
- 已改（`admin-web/src/RecycleWorkbench.vue`）：明细表改为逐件卡片布局（标题/编号/质检状态标签、自评品相与预估价信息条、实际品相/成交价/质检结论/瑕疵说明四字段表单、底部操作按钮），不再需要横向滚动；「保存质检」带独立加载态（保存中…），成功后只就地更新该条明细与订单状态为「质检中」（不整单重载，保留其他行未保存草稿），并刷新列表；提示改为右上角浮层 Toast（成功/失败样式区分、可关闭）；PASS 未填成交价、成交价非法等校验错误同样在浮层提示。
- 验证：`admin-web` 的 `npm run build` 通过；15173 页面实际登录 → 回收审核 → 待质检 → 查看/审核 → 点击「保存质检」，订单 4 明细 #5 保存成功（页面显示「质检通过」、已录成交价 ¥6.00，订单状态变为「质检中」，右上角出现成功提示），数据库 `recycle_item.inspection_result=PASS`、`recycle_order.status=QUALITY_CHECKING`，且「完成质检并生成报价」按钮已可点击。

### 小程序商品图不显示修复（缩略图淡入导致）

- 原因：上一轮“图片加载慢”优化把 `GoodsCover` 的 `<image>` 默认 `opacity: 0`、仅在 `@load` 触发后加上 `.is-loaded` 才显示（同时依赖 `?w=400` 缩略图）。在微信开发者工具中 `bindload` 未按预期触发（或缩略图请求异常）时，图片会一直停留在隐藏状态，只看到底层的「书/衣」渐变占位，表现为图片完全不显示。实测后端 18081 缩略图与原图均返回 200 有效 JPEG（18–48KB / 40–120KB），接口无问题。
- 已改（`miniapp/src/components/GoodsCover.vue`）：移除 `opacity:0` 与 `@load` 显隐门控，占位封面改为位于图片下层，图片作为普通可见元素加载完成后自然覆盖占位，不再依赖 `load` 事件；缩略图 `@error` 时自动回退一次原图（去掉 `?w=`），仍失败才回退占位；`lazy-load`、`aspectFill` 与详情页原图（`full`）保持不变。`dist/dev/mp-weixin` 已由监听构建自动重编（20:59），`vue-tsc --noEmit` 通过。
- 注意：如开发者工具仍显示旧效果，请点「编译」或「清缓存 → 全部清除」后重新编译；请确认导入的是 `miniapp/dist/dev/mp-weixin`（`dist/build/mp-weixin` 的接口域名是生产占位 `https://api.shiguang.example.com`，不能用于本地联调）。

### 小程序图片不显示（数据库重建后复发）处理（12-17 上午）

- 现象：改版 GoodsCover 后图片仍不显示。排查发现根因不在前端：今早 08:56 本地库被整体重建（Flyway 全量迁移 v15 + `dev/fixtures/demo.sql` 种子），14 个示例商品 `main_image` 全部变成 `/static/catalog/N.png`，而后端并无该静态目录（实测 404），小程序于是全部回退到「书/衣」占位封面；昨日上传绑定的 28 个商品图随重建丢失。
- 处理：重跑 `dev/seed-demo-images.py`（素材仍在 `.local/demo-images/out`），重新上传 8 张演示图并更新 14 个商品 `main_image=/api/file/{id}`，清理商品缓存 4 个；验证 `/api/product/home` 20 个商品位均带 `/api/file/...`，缩略图 `?w=400` 全部返回 200 有效 JPEG（28–34KB）。
- 提示：以后凡是重建过本地演示库（重跑 demo.sql）后，需再执行一次 `python dev/seed-demo-images.py` 才会有商品图；小程序端下拉刷新或等 60 秒缓存过期即可看到新图。

### 示例数据扩充：图书与服饰分类（12-17 09:15）

- 背景：原演示库仅 2+2 个子分类（小说/散文、上衣/外套）、14 个示例商品，分类页可选种类偏少。
- 已交付：
  - 分类扩充为图书 6 个子类（小说、散文、文学、历史、童书、教材教辅）+ 服装 6 个子类（上衣、外套、裤装、裙装、鞋靴、包袋配饰）；`dev/fixtures/demo.sql` 同步补充分类、16 个新示例商品（8 图书 + 8 服装，含 `book_isbn_master/book_product/book_sku` 与 `clothing_item`，图书双品相 SKU，服装含品牌/材质/瑕疵披露）。
  - 新增 4 张 AI 演示图（裤装/连衣裙/乐福鞋/帆布托特包），连同原有 8 张共 12 张；`dev/seed-demo-images.py` 的映射由“按商品 id”改为“按 `product_code`”，重建演示库或新增商品后仍可重复执行；已重新上传并按编码绑定全部 30 个商品，旧上传与旧缩略图已清理。
- 验证：`/api/product/categories` 返回图书 6 子类、服装 6 子类；`/api/product/list?categoryId=` 根分类合计图书 16、服装 14，12 个子分类各有商品；新商品详情接口返回图书作者/出版社/双 SKU 与服装 kind/品牌/材质/尺码/瑕疵，全部 30 个商品 `main_image` 为 `/api/file/...`，12 张图 `?w=400` 全部 `200 image/jpeg`（24–79KB）；关键词搜索 `休闲裤/乐福鞋/围巾/托特包/数学/雨夜` 均可命中（全文索引为 ngram 2-gram，单字如“裤”不命中属既有分词行为）。
- 未验证/注意：小程序端未做真机/开发者工具视觉走查（分类页会按 6 个子类横向滚动展示）；新增 4 张演示图为 AI 生成素材仅用于本地演示。

## 阶段十三：管理端商品管理（12-17）

- 背景：用户确认公司只回收并售卖二手图书与二手服装、没有全新商品；所有公司侧上新与商品管理功能（含让商品出现在小程序）都放进管理端，不另建平台。
- 已交付：
  - 后端 `CatalogAdminService` / `CatalogAdminController`（`/api/admin/products/**`、`/api/admin/categories/**`，ADMIN/OPERATOR）：列表筛选（状态/类型/分类含子类/关键词命中标题、商品编码、ISBN、服装编码）与分页、详情（图书 SKU/ISBN 主数据、服装属性、回收来源、待审版本、`issues` 上架检查清单、`canPublish`/`canPublishRevision`/`canTakeOffShelf`）、保存资料（标题/副标题/描述/分类/主图/售价/划线价/图书 SKU 售价/服装属性与品相材质瑕疵）、审核通过（调用 `ContentReviewService.decide(PASS)`）、上架（`publishNow` 校验问题清单后调 `PublishService.publish`）、下架（`OFF_SHELF`）、图书库存盘点调整（`book_sku.stock_qty` + `stock_adjust_log` + `inventory_event ADMIN_ADJUST`）、分类维护（两级、根分类保护、重名/引用校验）。
  - `PublishService` 支持 `OFF_SHELF` 重新上架返回 `RESHELVED`（已有发布记录的商品不再要求重新审核旧内容，未批准待审修订仍拦截）；`ContentReviewService.pendingMsOfReview` 在 H2 下 SQL 函数异常降级为 0（仅耗时统计用）；`ContentFactsService` 排序兼容 H2。
  - `RecycleAdminService` 服装结算入库状态由 `PENDING` 改为 `IN_STOCK`（原状态永远无法上架），分类改按 ISBN 主数据/名称匹配/类型根分类回退解析；迁移 `V16__catalog_admin.sql`（`category.product_type`、`stock_adjust_log`、历史服装回填）。
  - `admin-web/src/CatalogWorkbench.vue` 与 `App.vue`「商品管理」tab；沿用 Toast、独立按钮加载态、确认条交互。
- 验证：
  - `mvn -B -ntp -f backend/pom.xml clean install` BUILD SUCCESS，单测 **99 项**通过（`CatalogAdminAuditTest` 6 项覆盖列表与检查清单、图书改稿审核上架、服装属性补全上架、下架/重新上架/内容修订不触碰库存、库存审计与非法调整拒绝、分类维护约束）。
  - `npm --prefix admin-web run build`（`vue-tsc --noEmit && vite build`）通过。
  - 18082 临时实例冒烟（加载 V16）：无 token 拦截；`GET /api/admin/categories` 返回图书/服装根分类及各 6 子类；`GET /api/admin/products?status=ALL` total=30；分类新增→改名→删除与重名拦截（`20001 同一大类下已存在名为「小说」的分类`）；插入测试服装草稿 → detail `issues` 列出缺主图/品相/材质/瑕疵/描述 → 上传主图（`/api/file/ae2d...`）→ `PUT` 保存（待审版本 v1，描述 166 字）→ 未审核上架被清单拦截 → `approve`（`pendingApproved=true, issues=[]`）→ `publish` 返回 `PUBLISHED` 且正式标题更新、`/api/product/62` 200、搜索命中 → `off-shelf` 后 C 端详情 404、搜索 total=0 → 再次 `publish` 返回 `RESHELVED`、C 端恢复；商品 53 SKU 102 库存 1 → +1 后 2 并写审计（`ADMIN_ADJUST/ADJUST available_delta=1`）→ -1 后 1 → `-99999` 被 `10001 单次调整数量不能超过 9999` 拒绝。临时商品 62、审核记录、入库/盘点记录与上传文件已清理，演示数据 30 商品完好。
- 未验证/注意：管理端页面未在浏览器做像素级走查；IDEA 中 18081 仍是旧构建（`/api/admin/categories` 404），需重启加载 V16 与新接口，15173 管理端开发服务未启动；手工新建商品表单、回收价格规则维护页、真实 OCR/LLM 仍待后续。

## 阶段十四：真实上线可运营闭环（12-17）

- 背景：按“真实上线可运营”标准，补齐订单履约与售后、余额支付与提现出口、退款处理中补偿、AI 草稿/入库提示的闭环。
- 已交付：
  - 管理端 `OrderWorkbench.vue` + `App.vue`「订单与资金」tab（订单履约/提现审核）；`AdminTradeController` 列表（状态/关键词/待审退款筛选、分页）、详情（地址快照/支付/退款/明细）、发货必填物流单号、退款同意/驳回驳回申请；会员 `POST /api/order/{id}/refund-apply` 与订单详情物流/支付/退款进度字段；`PayService.payWithBalance` 余额支付（锁单锁余额、余额不足拒绝、真实渠道关单失败回滚、`ORDER_PAY` 流水、库存消耗）；`RefundService` 重写（会员申请待审/驳回/重申、余额或 mock 直接成功并退余额/回库存、真实渠道 `PROCESSING` + 补偿查询，`FAILED/REJECTED` 换退款单号重试）；`RefundCompensationJob`（`JobLock` 名 `refund-compensation`，60s 周期）；`WeChatPayService.queryRefund` 与 `WxPayService` 默认方法；`WithdrawService` + V17 `withdraw_request`（申请扣款 `WITHDRAW` 流水、待审列表、打款/驳回退回余额 `ADJUST` 流水、重复处理 409）；`BalanceService.logs` 返回扩展字段；`CatalogAdminService` 检查清单新增未入库确认提示；迁移 `V17__trade_balance_closure.sql`（`refund_record` 新列 + `withdraw_request`）。
  - 小程序：订单详情物流信息（单号复制/发货时间）、支付方式、退款进度卡、余额支付、申请退款（填原因）、确认收货；余额页提现表单（金额/方式/账号）与提现记录、流水类型与备注展示。
- 验证：
  - `mvn -B -ntp -f backend/pom.xml clean install` BUILD SUCCESS，全量单测 **108 项**通过（mall-auth 5 + mall-trade 16 + mall-recycle 24 + mall-ai 51 + mall-boot 12）。新增 `TradeClosureTest` 4 项、`WithdrawServiceTest` 4 项，`CatalogAdminAuditTest` 增至 7 项。
  - `admin-web` 的 `npm run build` 通过；`miniapp` 的 `build:mp-weixin:test` 通过。
  - 18082 临时实例（Flyway V17 成功应用）冒烟全部通过：余额 200.00 → 下单 A 余额支付扣 17.00/余额 183.00/`ORDER_PAY`/库存 `CONSUMED` → 管理端列表按订单号/昵称/状态与详情（地址、支付、明细）→ 会员申请退款 `APPLIED`、重复申请 409、管理端 `refundStatus=APPLIED` 命中 → 空单号发货 400「请填写物流单号后再发货」、退款冻结时发货 409 → 驳回 `REJECTED`（余额 183.00 不变、重复驳回 409）→ 重申后同意退款 `SUCCESS`（订单 `CANCELLED`、余额回到 200.00、`REFUND` 流水、库存恢复 1、再退款幂等）；订单 B 余额支付 13.00（余额 187.00）→ 空单号 400 → 发货 `SHIPPED`（写单号与 `shipped_by/shipped_at`）→ 会员详情可见物流与 `payChannel=BALANCE`、重复发货 409 → 确认收货 `COMPLETED` → 已收货订单申请退款并驳回；提现 50.00 申请扣款（余额 137.00，`WITHDRAW` 流水），非法金额/方式 400，管理端待审列表含会员昵称，驳回后余额 187.00 + `ADJUST` 流水 + 重复处理 409，再提现 20.00 审核打款 `PAID`（余额 167.00、不可重复审核）；流水字段 `id/changeType/amount/balanceAfter/refNo/remark/createdAt` 齐全且类型覆盖 `ORDER_PAY/REFUND/WITHDRAW/ADJUST`；会员访问管理端订单/提现接口 403；`scheduled_job_lock` 存在 `refund-compensation` 租约行。测试数据、临时脚本/日志与 18082 进程均已清理，演示库 4 订单/30 商品/1 历史退款记录保持原样。
- 未验证/注意：真实微信支付/退款渠道未用真实商户号联调（`WeChatPayService.queryRefund` 等仅通过桩/单测）；退款处理中补偿在真实渠道的端到端回调未实测；管理端与小程序新页面未做浏览器/真机像素级走查；18081 需在 IDEA 重启加载 V16+V17 与新接口；小程序需重新编译。

## 阶段十五：小程序体验与合规完善（12-17 续）

- 背景：在阶段十四交易闭环基础上，按小程序上线体验补齐合规提示、运营常用操作与时效提醒。
- 已交付：
  - 合规与帮助：新增 `pages/help.vue`（常见问题 10 条手风琴、品相分级说明、`open-type="contact"` 在线客服、协议入口）与 `pages/agreement.vue`（用户协议 / 隐私政策双 tab，`?type=terms|privacy`，同意后写入 `mall-privacy-agreed`）；`pages.json` 注册、`mine.vue` 菜单增加「帮助与客服」「用户协议与隐私政策」；`index.vue` 首次启动弹出隐私提示（同意记录本地标记，取消跳转协议页）。
  - 购物车：`cart.vue` 新增全选/取消全选、删除所选、失效商品提示与一键清除。
  - 地址：`address.vue` 新增一键导入微信收货地址（`uni.chooseAddress`，`manifest.json` 声明 `requiredPrivateInfos: ["chooseAddress"]`），校验手机号并保存，拒绝授权/不支持时提示手动填写。
  - 支付时效：`order/detail.vue` 待支付倒计时（基于 `expiresAt`）与超时自动刷新；`order/list.vue` 待支付倒计时、下拉刷新、上拉加载更多；`pages.json` 为订单列表开启 `enablePullDownRefresh`；`utils.ts` 新增 `parseDate`、`countdownText`。
  - 商品：`goods/detail.vue` 新增朋友圈分享与分享菜单开启；`ProductService.detail` 返回 `soldOut`（服装按 `clothing_item.status`、图书按 SKU 库存合计），售罄服装详情正确显示已售罄并禁用购买。
  - 后端：`OrderService.list` 返回 `expiresAt`，供订单列表倒计时使用。
- 验证：
  - `miniapp` 的 `vue-tsc --noEmit`、`build:mp-weixin:test` 通过；构建产物包含 `pages/help`、`pages/agreement` 且 `app.json` 含 `requiredPrivateInfos: ["chooseAddress"]`。
  - 后端 `mvn -B -ntp -f backend/pom.xml clean install` 通过，全量 **108 项**单测通过（`OrderListSummaryTest` 增加 `expiresAt` 断言）。
  - 18082 临时实例实测 `/api/product/11` 返回 `soldOut`、`/api/order` 返回 ISO 格式 `expiresAt`（供倒计时解析），进程与日志已清理。
- 未验证/注意：未在微信开发者工具/真机做界面像素级走查；`chooseAddress` 需在小程序管理后台「用户隐私保护指引」声明收货地址用途后方可在正式版调用；客服会话需在微信后台配置客服人员；首次启动隐私提示为轻量实现，正式审核前可按微信最新隐私协议要求接入官方隐私授权组件。

## 会员收藏、浏览足迹与相似推荐（12-17 续）

- 交付：
  - Flyway `V18__member_favorite_history.sql`：`member_favorite`、`browse_history`（均按 `member_id` 隔离，外键与索引齐全）。
  - 后端 `mall-product` 新增 `FavoriteController` / `MemberEngagementService`：收藏列表/状态/新增/取消（幂等、已下架保留标记 `available=false`、已删除过滤、不存在返回 404）；足迹记录（去重累加次数与刷新时间）/列表/单条移除/清空；`ProductService.recommendations` + `GET /api/product/{id}/recommendations`（公开白名单；同分类优先、销量排序、过滤售罄/下架/删除/自身、最多 6 件、catalog 版本化缓存 2 分钟）。
  - 小程序新增 `pages/favorites.vue`「我的收藏」与 `pages/history.vue`「浏览足迹」，`pages.json` 注册、`mine.vue` 增加入口；`goods/detail.vue` 增加收藏按钮、静默记录浏览足迹与底部「相似好物」推荐。
- 验证：
  - `MemberEngagementTest` 4 项通过（收藏幂等/会员隔离/已下架与已删除、收藏分页与软删除过滤、足迹累加/移除/清空、推荐排序与过滤上限）；后端全量 `mvn clean install` 通过，共 **112 项**单测（mall-auth 5、mall-product 4、mall-trade 16、mall-recycle 24、mall-ai 51、mall-boot 12）。
  - 小程序 `vue-tsc --noEmit`、`build:mp-weixin:test` 通过；`dist/build/mp-weixin` 与 `dist/dev/mp-weixin` 均已刷新（18 个页面，包含 favorites/history）。
  - 18082 临时实例（Flyway V18 成功应用）冒烟：匿名推荐返回 `['4','3','2','61','60','59']`（无自身与售罄）、不存在商品 404；匿名访问 `/api/favorite`、`POST /api/history/1` 均 401；登录会员 1 收藏/重复收藏/状态/列表（`favoritedAt` 为 ISO 时间，`available=true`）通过；重复浏览 `view_count=2`、列表两条按时间倒序、单条移除（二次 `removed=false`）、清空 `cleared=1`；取消收藏与重复取消均幂等；`member_favorite`/`browse_history` 表已清空，18082 进程、临时脚本与日志已清理。
- 未验证/注意：未在微信开发者工具/真机做收藏页、足迹页与推荐区的像素级走查；`miniapp` 两套产物目录（`dist/dev` 与 `dist/build`）指向不同 appid，导入微信开发者工具时需确认目录并重新编译；本轮未做真实微信订阅消息/物流轨迹/客服人工配置等外部能力联调。

## 小程序运营位配置（12-17 续，阶段十六）

- 交付：
  - Flyway `V19__ops_content.sql`：`ops_banner`、`ops_notice`、`ops_hot_keyword` 三张表及默认数据（3 Banner / 1 公告 / 6 热搜词，与原写死文案一致）。
  - 后端 `mall-product`：`OpsService`、`OpsContentController`（公开 `GET /api/ops/content`，已加入 `PUBLIC_PATHS`，仅返回启用项、按 sort/id 排序、缓存键含 ops 版本 TTL 3 分钟）、`OpsContentAdminController`（`GET /api/admin/ops/content` + Banner/公告/热搜词 `POST/PUT/DELETE`，ADMIN/OPERATOR 可用）。变更即递增 ops 版本使公开缓存立即失效。校验覆盖必填/长度/配色/站内路径/Tab 白名单/排序范围/热搜词唯一（409）/不存在（404）。
  - 管理端 `admin-web/src/OpsWorkbench.vue` + `App.vue` 新增「运营配置」tab：三 Tab（首页 Banner / 公告栏 / 热门搜索词），新增/编辑/启停/删除二次确认/排序/更新时间/跳转与配色展示。
  - 小程序：`utils.ts` 增加运营类型、`OPS_PATH` 与默认兜底；`index.vue` 公告栏（搜索框下方，多条纵向轮播）+ Banner 改为读取后端配置（失败用缓存/默认，无启用 Banner 不渲染）；`search.vue` 热门搜索词读取后端配置（失败回退 `HOT_KEYWORDS`）。
- 验证：
  - `OpsContentTest` 3 项通过（仅启用项与排序、Banner CRUD 与 15+ 非法参数、公告与热搜词 CRUD 及唯一性）；后端全量 `mvn clean install` 通过，共 **115 项**单测（mall-auth 5、mall-product 7、mall-trade 16、mall-recycle 24、mall-ai 51、mall-boot 12）。
  - `admin-web` 的 `npm run build` 通过；小程序 `vue-tsc --noEmit`、`build:mp-weixin:test` 通过；`dist/build/mp-weixin` 与 `dist/dev/mp-weixin` 均已刷新，产物含 `notice-bar` 与 `/api/ops/content`。
  - 18082 临时实例（Flyway V19 成功应用）冒烟：`/api/ops/content` 匿名返回默认 3/1/6 条；`/api/admin/ops/content` 匿名 401、会员 403、管理员 200；先缓存公开内容，再新增 Banner 后公开接口立即返回新 Banner（缓存版本失效）；非法参数（空标签、b-red、外链、`/pages/recycle/create`+tab、负排序）全部 400 且不落库；更新为 Tab 跳转并停用后公开内容不再返回；不存在记录 PUT/DELETE 404；公告与热搜词 CRUD、重复热搜词（新增与更新）409、改回自身关键词不误报；冒烟结束数据恢复默认 3/1/6 条，脚本、日志与 18082 进程已清理。
- 未验证/注意：未在浏览器/微信开发者工具走查「运营配置」页、首页公告栏与搜索页热搜词的实际视觉效果；已有运维接口 `GET /api/admin/ops/cache-stats` 仍由 `cn.shiguang.ops.OpsController` 提供，新运营配置接口路径为 `/api/admin/ops/content` 与 `/api/admin/ops/{banners|notices|hot-keywords}`；18081 需在 IDEA 重启加载 V19 与新接口；小程序与 15173 管理端需重新构建/编译。
