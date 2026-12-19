# 开发接续计划 · 2026-12-16

> 历史计划，记录阶段目标和当时的工程状态。当前实现见[项目首页](../README.md)和[验证记录](verification.md)。已执行的 Flyway 脚本应保留原样，新增变更使用新版本迁移。

## 接续状态

阶段一至三已验收（见 acceptance.md）。阶段四~六已验收，3 项缺陷当日修复并补齐 search / file upload / 并发下单实测。阶段七 AI 基础设施已完成并回归（普通/结构化对话、ai_call_log、Prompt 模板、真实计费路径下日预算 50003 拒绝均已验证）。

阶段八 AI 商品数据处理管线已完成并验收（2026-12-16，见 acceptance.md）：
- Flyway V9（ai_task 租约/版本/步骤明细、ai_source_draft、category_attr_dict、attr_synonym、ai_mock_ocr_rule、Prompt 种子与字典种子）。
- mall-ai 通用 aiTaskPipeline：PENDING→PROCESSING→SUCCESS/FAILED/REVIEW，有界线程池+信号量按租约领取，过期租约回收，version+lease_owner 防旧执行者写回，失败自动重试与终态，REVIEW 断点续跑；任务级调用次数/预估费用上限。
- OcrClient 适配层（MockOcrClient 规则驱动可模拟失败 / CloudOcrClient 真实签名骨架）、ImagePreprocessor 工具类。
- 图书 5 步责任链（ISBN 提取 → 主数据补全 → 标准化含 LLM 分类 → 校验去重 → 建档/修订/QC 补录）；服装 4 步责任链（属性提取 → 字典标准化 → 置信度 REVIEW → 复用建档）。
- 管理端 /api/admin/ai/pipeline/*（发起/列表/详情/重跑/REVIEW 列表与修正/recycle-isbn/attr-dict/mock-ocr）与 admin-web AI 管线页。

阶段九 AI 内容生成与人工审核工作台已完成并验收（2026-12-16，见 acceptance.md）：
- Flyway V10（product 描述/待审/批准/发布内容版本与摘要、入库确认状态；ai_review_task 扩展 CONTENT/MANUAL 类型与快照、最终摘要、审核耗时、失效标记；ai_call_log.prompt_version；prompt_template.gray_ratio；5 条 few-shot 模板种子）。
- 内容生成复用 aiTaskPipeline（任务类型 GOODS_CONTENT_GENERATE，5 步：CONTENT_LOAD → TITLE_GENERATE → DESC_GENERATE → ATTR_FILL → CONTENT_SAVE）：图书/服装双场景标题与描述、服装缺失属性补全（置信度阈值 0.7，高置信填候选、低置信留空进审核）、结果只写 pending_* 不覆盖正式字段。
- GoodsContentService：单条/批量生成（≤50 条逐条独立成功/失败）、待审详情、人工编辑待审（生成 MANUAL 待审并作废旧批准/旧待审）、模板版本对比；ContentReviewService：合并阶段八低置信 REVIEW 与本阶段 AI 内容待审的工作台、PASS/MODIFY/REJECT 三种结论（记录审核人/版本/结论/修正内容/耗时，绑定 content_version 与 pending_hash）、统计接口（通过率/人工修正率/字段级 AI 采纳率/平均审核耗时）；PublishService：入库确认（inventory_event 幂等，图书按 SKU 加库存、服装 PENDING→IN_STOCK）、显式发布事务（来源入库确认、价格、品相/库存/瑕疵/材质、未核实赠品/奖项/版本/笔记/材质拦截、当前版本批准校验、已上架纯文案修订不触发入库、清商城缓存）；ContentValidator 主张识别与内容摘要。
- 管理端 /api/admin/ai/content/*、/api/admin/ai/review/*、/api/admin/ai/publish/*；PromptTemplateService 灰度切流（按 routingKey 确定性分桶）与 ai_call_log 记录模板版本、/prompts/{id}/gray、/calls/prompt-versions；admin-web 新增「内容审核」页（ContentWorkbench.vue）；小程序详情页展示正式 description。

阶段十 AI 智能定价系统已完成并验收（2026-12-16，见 acceptance.md 与 pricing-demo.md）：
- Flyway V11（price_factor_snapshot 扩展因子列；price_cost_batch / price_cost_issue / price_adjust_task / pricing_report / pricing_policy；price_change_log、recycle_item 扩展；PRICE_ANOMALY / PRICE_REPORT 模板种子）。演示数据独立在 dev/pricing-demo.sql，一键验收脚本 dev/pricing-verify.py（53 项断言）。
- mall-ai：PricingPolicyService（策略读取/更新/回测门禁/自动开关）、PricingEngine（纯函数三层引擎：L1 成本+履约→基准价→品相/库龄阶梯 5%/30 天下限 0.6/热销≤10%→最低毛利；L2 同款同品相 90 天净成交 P25/P50/P75 加权→底价冲突；确定性守卫未限幅偏差>30% 挂起；每日累计 15% 与热销 10% 限幅及限幅后毛利校验；冷启动回退纯规则）、MarketPriceService（接口 + Mock 行情系数）、PricingFactorService（因子加载/净成交统计/成本批次 FIFO/出库事件监听）、PricingAnomalyService（L3 异常识别，只标记不改价，异常/无效转人工）、PricingReportService（周报统计与 Markdown 存档）、PricingOrderService（快照、每日建议单、同日幂等与冲突重算、显式启用/异常单处理、人工改价、服装一次性出价、回测、历史曲线、策略）、PricingJobs（02:00 快照 / 02:30 建议单 / 周一 03:00 周报）。
- mall-recycle：SalePricingLinkService（读取上个已完成周期快照聚合库存/近 30 天销量）、RecycleLinkPolicy（积压 ×0.85 / 热销 ×1.05 / 中性 1.0，阈值可配）、回收估价联动与确认报价冻结（priced_at）、结算入库回写成本批次（source_type=RECYCLE）。
- mall-trade：支付消耗库存后发布 StockConsumedEvent，由 FIFO 写 price_cost_issue 明细。
- 管理端 /api/admin/pricing/*（policy/auto/backtest/snapshot/run/orders/preview/resolve/manual-price/reprice/reports/history）与 admin-web「智能定价」页（PricingWorkbench.vue + PricingExplain.vue）。
- 单测 64 项通过（mall-ai 44、mall-recycle 17、mall-boot 3）。

阶段十一 性能优化、监控与部署上线已完成并验收（2026-12-16，演示通过，见 acceptance.md）：
- Flyway V12（`cache_invalidation_event` 审计/重试表 + 7 个二级索引：订单 member+status+id、status+id；ai_call_log scene+time、created_at；price_adjust_task status+id；balance_log member+created_at+id；price_change_log product+sku+created_at）。
- mall-common：`CacheService`（`mall:cache:` 前缀、key 清单 categories 10min / detail 5min / home 5min / hot 30min / list+search 2min 版本号失效；TTL 0~10% 抖动；空值 60s；热点详情滑动窗口 QPS 探测自动延长 TTL 至 30min；命中率 Micrometer 指标与 stats）、`TraceIdFilter`（X-Trace-Id / MDC）、`BizLogger`（ai_call/order_status/stock_change/price_change JSON 事件）、`BizMetrics`（订单计数、支付成功率 5min 滚动窗口）、`Json`/`ProductChangedEvent`；`logback-spring.xml` 按天滚动 + 异步落盘；业务日志全量带 traceId。
- mall-product：删除旧 `ProductCache`，`ProductService` 统一接入 CacheService；`CacheInvalidator` 监听 `ProductChangedEvent`（AFTER_COMMIT 同步 Redis pipeline 失效 home/hot/detail + catalog 版本递增；审计事件单线程攒批异步落库，失败由 `@Scheduled` 每 10s 重试、10s×attempts 退避、5 次 DEAD；事件在事务回滚时不触发）。
- mall-trade：`OrderService.list` 支持 `cursor` 游标分页（keyset `id<?`）；`AdminTradeController.list` 改延迟关联并支持 `cursor`；下单/支付/取消/超时/退款/发货/确认收货/库存变更接入 BizLogger 与 ProductChangedEvent；`PayService` 支付成功/失败埋点支付成功率；`CartService` 修复 MySQL `ON DUPLICATE KEY UPDATE` affected rows 误判导致重复加购 500 的缺陷；新增 `WeChatPayService`（prod 占位，明确报错不降级模拟）。
- mall-ai：`AiCallLogger` 输出 ai_call 事件；`AiCostMetrics`（`mall_ai_cost_today`/`mall_ai_daily_limit`/`mall_ai_budget_usage_ratio`）；`PricingOrderService` 改延迟关联列表、价格历史倒序 LIMIT 走新索引、改价写 price_change 事件；`PublishService` 改用事件失效缓存；`ExternalMarketPriceService`（prod 无行情源时不模拟，返回 null）；FIFO 出库写 stock_change。
- mall-boot：`/api/admin/ops/cache-stats`（缓存命中率/命名空间/热点/失效事件统计）；Actuator + Micrometer Prometheus（`/actuator/prometheus`）；`application-prod.yml`（独立管理端口 8082、关闭 Swagger、强制真实渠道开关、连接池参数）与 `ProdGuard`（EnvironmentPostProcessor 启动期拒绝 mock/演示口令/默认密钥/Swagger/过度暴露端点，本地演练通过）；`ApiContractTest` + 新增 `ProdGuardTest`（单测共 68 项）。
- deploy/：`docker-compose.prod.yml`（mysql 数据卷+慢查询表挂载+healthcheck / redis requirepass+AOF / api 健康检查+unless-stopped / backup 每日 mysqldump+uploads 打包保留 7 天 / nginx HTTPS 占位+gzip+静态+uploads+API 反代并屏蔽 actuator/swagger / 可选 monitor profile：Prometheus+Grafana）；`Dockerfile` 多阶段+layertools 分层缓存；`prometheus.yml`+`alert-rules.yml`（支付成功率<95%、AI 成本超日限额 80%、健康检查失败等）；`grafana/` 数据源/看板（10 面板）；`mysql/conf.d/slow.cnf`；`backup.sh`/`restore.sh`（隔离库恢复演练约 5 秒，库+图片一致）；`.env.prod.example`。
- miniapp：`.env.development/.env.test/.env.production` 三套环境与 `build:mp-weixin:test|prod`，构建产物注入各自 API 域名。
- 文档：`docs/sql-optimization.md`（10+ 核心 SQL EXPLAIN 前后对比与深分页）、`docs/benchmark.md`（自写 `dev/bench.mjs` 50/100 两档压测与瓶颈结论）、`docs/release-checklist.md`（审核材料/合法域名/灰度/回滚/ProdGuard 演练）、`docs/backup-drill.md`（备份恢复演练/RPO/RTO）、`docs/architecture.md` 演进路线。
- 本地压测脚本：`dev/perf-seed.sql`（压测数据，可重复执行）、`dev/perf-cleanup.sql`、`dev/perf-prep.py`（压测会员令牌/游标路径）、`dev/bench.mjs`（等价 wrk 语义：list/search/detail/order/orders/admin-orders）。

阶段十二 真实渠道接入落地与多实例上线准备已完成（2026-12-16，本地自动化与配置演练通过；真实商户联调/Docker 实机待下一阶段，见 acceptance.md 与 docs/wxpay-v3.md）：
- Flyway V13（`scheduled_job_lock` 定时任务租约锁表）。
- mall-common：`JobLock` 接口 + `JdbcJobLock`（条件 UPDATE 抢占过期锁/续租 → INSERT，owner 校验释放，租约兜底）；pom 引入 `spring-boot-starter-jdbc`。
- mall-trade：`WxPayCrypto`（SHA256-RSA 签名/验签、APIv3 `WECHATPAY2-SHA256-RSA2048` 请求头、JSAPI `paySign`、AES-256-GCM 解密、PKCS#8 私钥/PEM 证书解析）；`WeChatPayService` 真实 APIv3 实现（JSAPI 下单、应答与回调验签、±300s 时间戳防重放、平台证书下载/缓存 12h/未知序列号限频刷新、查单/关单/退款；`@Autowired` 主构造器 + 包级测试构造器）；`WxPayService` 扩展（`Prepay`/`NotifyResult`/`isMock`/`verifyNotify`/`refund`/`close`/`queryTradeState`）；`MockWxPayService` 适配；`PayService`（会员 openid、订单描述、`prepay_id` 落库与复用重新签名）；`PayController`（真实模式原始报文验签回调、`/api/pay/refund-notify`、微信格式 200 SUCCESS/500 FAIL）；`RefundService`（真实退款受理 SUCCESS/PROCESSING、`handleNotify` 终态幂等）；`WeChatPayServiceTest` 8 项（自签证书夹具 + 本地 HttpServer 桩）。
- mall-auth：`WeChatApi` 支持 `wx.api-base`；`WeChatApiTest` 5 项（本地 HttpServer 桩）；`AuthConfig.PUBLIC_PATHS` 增加 `/api/pay/refund-notify`。
- mall-boot：`ProdGuard` 新增真实渠道校验（`WX_APPID/WX_SECRET`、`WXPAY_MCHID/WXPAY_APPID/WXPAY_SERIAL_NO/WXPAY_API_V3_KEY` 32 字节、`WXPAY_PRIVATE_KEY_PATH`、`WXPAY_NOTIFY_URL` https）；`ProdGuardTest` 5 项；`JobLockTest` 4 项（H2 test 依赖）；`application-prod.yml` 增加 `wxpay.private-key-path/platform-cert-path/notify-url/refund-notify-url/api-base`。
- 定时任务接入 `JobLock`：`PricingJobs` 3 个任务（2h 租约）、`CacheInvalidator.retryPending`（60s）、`OrderExpiryJob`（30s）。
- deploy：新增 `alertmanager.yml`；`prometheus.yml` alertmanagers → `alertmanager:9093`；`docker-compose.prod.yml` monitor profile 增加 `alertmanager` 服务/卷、api 增加 `WXPAY_*` 环境变量与 `./secrets:/app/secrets:ro` 只读挂载；`.env.prod.example` 增加 `WXPAY_PRIVATE_KEY_PATH/WXPAY_PLATFORM_CERT_PATH/WXPAY_NOTIFY_URL/WXPAY_REFUND_NOTIFY_URL/WXPAY_API_BASE`；`.gitignore` 增加 `deploy/secrets/`。
- miniapp：`pages/order/list.vue` 改用 `cursor` 加载更多（每页 20）；`pages/order/detail.vue` 真实模式 `uni.requestPayment` + `pay-status` 轮询（mock 模式保持原逻辑）；test/prod 构建通过。
- 验证：全量单测 86 项通过；Flyway V13 已应用；mock 下单→支付（复用 prepay）→模拟回调→整单退款回归通过；prod 配置演练（缺字段 exit=1；合规启动加载平台证书；18090 actuator/swagger 404；18092 仅 health/prometheus；本地登录 50002；模拟/伪造回调 500 FAIL；真实支付尝试 502/50002 且回滚无 pay_record）。
- 文档：新增 `docs/wxpay-v3.md`；更新 `docs/release-checklist.md`、`docs/acceptance.md`、`README.md`。

## 下一阶段（阶段十三：预发实机部署与真实商户联调上线）

阶段十二把渠道与多实例项推进到「代码 + 本地自动化验证通过」；下一阶段聚焦真实环境上线与联调：
1. **Docker 实机验证**：在有 Docker 守护进程的预发/生产主机执行 `docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml up -d --build`，实测镜像构建缓存分层、Nginx TLS/证书续期、api 健康检查自动重启、backup 容器定时备份与恢复、`--profile monitor` 的 Prometheus + Alertmanager + Grafana（替换 `deploy/alertmanager.yml` 占位 Webhook 为真实通知网关并验证测试告警送达）。
2. **真实微信支付 V3 与登录联调**：按 `docs/wxpay-v3.md` §5 使用真实商户号/证书/APIv3 密钥/AppSecret 完成登录、JSAPI 支付、回调验签、退款、退款回调与对账；将 `docs/acceptance.md` 中真实渠道项由「演示通过」升级为「真实通过」。
3. **其他真实外部系统**：接入真实 LLM/OCR 供应商 Key 与国内合规链路、真实行情源 `ExternalMarketPriceService` 适配、旧回收系统与外部书库正式对账与故障恢复演练。
4. **生产数据量与容灾**：真实数据量下复测备份恢复 RTO/RPO，评估开启 binlog 增量备份/异地备份；补充退款 `PROCESSING` 查询补偿任务与微信支付账单下载对账、平台证书定时轮换任务。
5. **多实例与定时任务**：评估定时任务租约心跳续租（当前租约 2h/60s/30s 无自动续租，依赖 NTP）；多实例部署演练 `JobLock` 互斥与 `cache_invalidation_event` 补偿。
6. **小程序提审上线**：按 `docs/release-checklist.md` 备齐类目资质、隐私协议、支付商户资质、ICP 备案与合法域名，体验版真机验证真实支付与 `cursor` 加载更多 → 提审 → 分阶段灰度 → 全量。

## 遗留与注意

1. CloudOcrClient 真实签名请求、真实多模态 LLM 图片输入、真实 LLM Key 联调与容器实机运行仍待验证（当前 mock 全流程可演示）。
2. `ai_task` 由 AI 管线异步调度，手动改库构造过期租约验证时注意 lease_owner 与 version 条件；本地联调可用 `POST /api/admin/ai/pipeline/mock-ocr` 注入条码/文本/失败次数。
3. 阶段八管线草稿仍需先入库确认（`POST /api/admin/ai/publish/{productId}/inbound`，图书需 skuId+quantity）并审核通过后可发布；回收结算草稿自动视为已入库确认。本地验收遗留：商品#35（无印良品 上衣）已入库确认但因 flaw_desc 为空被发布拦截，需补瑕疵披露并重新审核；商品#32 最终已人工修正并发布。
4. MockLlmClient 对同场景输出确定，模板对比 identicalOutput=true 属预期；未核实主张在审核与发布两处双重拦截，需 MODIFY 删除或先把主数据标记 VERIFIED / 补结构化字段。
5. 阶段九本地验收数据：商品#30/#31/#32/#33/#34 已上架 ON_SALE（库存事件各 1 条）；prompt_template 留有 GOODS_TITLE_BOOK v2（id=11，gray=0）、GOODS_TITLE_CLOTHING v2（id=12，gray=0）备用模板；admin-web 新页面未做浏览器逐项点击验收。

6. 阶段十遗留/注意：
   - `PricingJobs` 的 cron 已注册但未拨系统时间实测触发；多实例部署时三个定时任务需要互斥（如 ShedLock 或数据库锁），否则可能并发跑快照/建议单（表有唯一键与幂等刷新兜底，但会产生无效 LLM 调用）。
   - 本地演示库最终状态：`pricing_policy.auto_enabled=1, backtest_passed=1`（演示后如需恢复“默认只试算”，调用 `POST /api/admin/pricing/auto {"enabled":false}` 或 SQL 重置）；8 个 `DEMO-P10-%` 商品（43~50）与 34 个定价对象、当日及上一业务日快照保留供查看；`ai_call_log` 留有 PRICE_ANOMALY / PRICE_REPORT 验收记录。
   - 若直接改 SQL 复位演示价格，需清 Redis 商城缓存（`redis-cli -p 16379 FLUSHDB`）后再校验 `GET /api/product/{id}`；重新导入 `dev/pricing-demo.sql` 会生成新的主键，`dev/pricing-verify.py` 需用 `DEMO_*` 环境变量指向新 ID。
   - 历史非演示商品无成本批次，每日建议单会显示 `MISSING_COST / MANUAL_REVIEW`；真实 LLM Key 下 PRICE_ANOMALY/PRICE_REPORT 的质量评估、真实行情源适配器（MarketPriceService 目前只有 Mock）仍待后续验证与扩展。

7. 阶段十一遗留/注意：
   - 本机 Docker 守护进程未启动：`deploy/Dockerfile` 与 `docker-compose.prod.yml` 仅完成 `docker compose ... config -q` 离线校验与宿主机脚本实跑（backup/restore/nginx 配置审查），未实际构建镜像与启动容器；需在预发环境实跑。
   - 真实微信登录/支付 V3 未联调（`WeChatApi` 实测返回 `40013 invalid appid`，`WeChatPayService.prepay` 明确返回「微信支付 V3 尚未接入真实渠道」）；生产配置演练使用的 `WX_*`/`WXPAY_*` 为占位值，临时 MySQL 用户 `mall_prod`（强口令）与独立 Redis 16380（已停止）仅用于本地演练，可在清理时 `DROP USER 'mall_prod'@'%'`。
   - 告警规则文件随附但未接真实 Alertmanager/通知通道；`MallContainerUnhealthy` 依赖 cAdvisor 指标（未在 compose 中启用）。
   - 压测工具为自写 `dev/bench.mjs`（环境无 JMeter/wrk），单机同机压测；下单接口因新增同步缓存失效 pipeline、结构化事件日志与审计落库，QPS 较阶段十基线下降 9%~13%（355~368 单/秒），详情持平（约 12.2k QPS），列表 +125%~+144%，深分页游标 +37.6 倍；数据与瓶颈分析见 `docs/benchmark.md`。
   - 会员订单按状态深分页（`status=COMPLETED` 占比 75%）优化器仍选 `member_id` 索引，OFFSET 深分页未改善，接口已提供 `cursor` 游标分页作为正解；前端/小程序列表建议优先使用 `cursor`。
   - `/actuator/prometheus` 在本地（profile=local）与业务同端口 18081；生产通过 `application-prod.yml` 独立管理端口（`MANAGEMENT_PORT`）+ Nginx 屏蔽 `/actuator/` 受限。
   - 本地演示库已在验收后执行 `dev/perf-cleanup.sql` 清理压测数据并清空 `cache_invalidation_event`（当前 `product` 28、`member` 2、`order_master` 35、`ai_call_log` 228、`price_change_log` 8）；压测原始 JSON 保留在 `.local/bench/`，EXPLAIN 原始输出在 `.local/explain-*.txt`；演练临时用户 `mall_prod` 已删除，独立 Redis 16380 已停止。
8. 阶段十二遗留/注意：
   - 真实商户凭据未联调：`WeChatPayService`/`WxPayCrypto`/`WeChatApi` 仅通过自签测试证书与本地 HttpServer 桩单测（`WeChatPayServiceTest` 8 项、`WeChatApiTest` 5 项）及占位配置 prod 演练验证；`docs/wxpay-v3.md` §5 真实联调清单尚未执行。
   - Docker 守护进程仍未启动：新增 `alertmanager` 服务、`secrets` 挂载与 `WXPAY_*` 环境变量的 compose 仅通过 `docker compose ... config -q` 离线校验；`deploy/alertmanager.yml` 的 Webhook 为占位地址，未接真实通知网关。
   - 微信支付实现边界：未引入官方 `wechatpay-java` SDK；退款 `PROCESSING` 依赖回调，未实现退款查询补偿任务；未实现账单下载对账与平台证书定时轮换（按需下载 + 未知序列号限频刷新 + 12h 缓存）。
   - 定时任务锁：依赖节点 NTP 时钟同步，租约无自动续租（`pricing-*` 2h、`cache-invalidation-retry` 60s、`order-expiry` 30s），任务超时可能并发（关单与补偿幂等兜底）；`scheduled_job_lock` 每任务保留一行，属预期。
   - 小程序真实支付分支（`uni.requestPayment` + `pay-status` 轮询）与 `cursor` 加载更多仅通过 test/prod 构建验证，未在真机/微信开发者工具中联调真实支付。
   - 本地演示库状态：`product` 28、`member` 2、`order_master` 37（新增 75611 已退款取消、75612 prod 演练已取消）、`refund_record` 2、`cache_invalidation_event` 5（DONE）、`scheduled_job_lock` 2 行（本地调度维护）；Flyway 最新 version=13；`.local/prod-secrets/` 为测试自签证书夹具、`logs/prod/` 为演练日志（均不入库）；临时 MySQL 用户 `mall_prod` 已删除、独立 Redis 16380 已停止；本地 18081 运行阶段十二最终 jar。

## 全项目排查记录（2026-12-16，阶段十二收尾后）

已修复：
1. **超时关单状态机缺陷（P1）**：`expireOrders` 置 `CLOSING` 后 `releaseOrder` 仅匹配 `CREATED` 导致订单永久停留 `CLOSING`（本地 4 笔：8/9/10/12）。已改 `releaseOrder` 匹配 `CREATED/CLOSING`，新增 `OrderExpireTest` 2 项回归，新增 **Flyway V14** 修复存量（本地已应用，CLOSING=0）；最新迁移版本更新为 **V14**，单测共 **88 项**。
2. **生产 compose AI/OCR 密钥变量注入缺口（P1）**：`api` 容器新增 `env_file: ./.env.prod (required: false)` 并透传 `AI_PROVIDER`/`AI_MODEL`；`.env.prod.example` 补充 AI/OCR 密钥变量说明（`ai_provider_config.key_ref` 指向的环境变量名写入该文件即可）。
3. `.gitignore` 增加 `.workbuddy/`；`docs/acceptance.md` 增加「全项目排查与修复」记录，`docs/release-checklist.md`、`README.md` 同步 V14 与说明。

仍待处理（非本轮改动范围）：
- 版本库仍有大量未提交改动（46 M + 117 ??，阶段八~十二），需按阶段提交归档。
- `CloudOcrClient` TC3 签名仍为骨架（TODO）；退款 `PROCESSING` 无查询补偿任务（`next_check` 仅写入）；MyBatis-Plus 依赖未实际使用（`JdbcTemplate` 41 处 / Mapper 0）。
- 真实商户联调、Docker 实机、真实告警通知网关、小程序真机支付验证等阶段十三项不变。
