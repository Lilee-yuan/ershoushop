# 拾光集开发记录

> 从原 README 归档，保留各阶段的实现说明与当时的测试数据。当前启动与验收方式以[项目首页](../README.md)和[交易验证](checkout.md)为准。命令均从仓库根目录执行。

## 本地开发

使用 JDK 17、Maven 3.9、Node.js 24、npm 11。存储基线为 MySQL 8.4、Redis 7.4。以下从项目根目录运行，Windows PowerShell 可使用 npm.cmd。仅用于本地开发。

### 本机预览

当前电脑已有隔离的开发测试库。开发时可在项目目录的 PowerShell 7 中运行下列命令。第一条在前台启动 Java，后两条在新终端运行。若服务已在运行，直接打开页面即可。

```powershell
./dev/start-local.ps1
$env:MALL_BACKEND = 'http://127.0.0.1:18081'
npm.cmd --prefix admin-web run dev -- --host 127.0.0.1 --port 15173 --strictPort
```

[运营端](http://127.0.0.1:15173/) · [后端健康](http://127.0.0.1:18081/actuator/health) · [接口文档](http://127.0.0.1:18081/swagger-ui/index.html)

本机脚本仅复用当前工作区的 .local 测试环境，应用端口为 18081，MySQL 为 13306，Redis 为 16379。测试数据目录在 .local/data，因 Windows 路径兼容性通过 .local/junction 记录的目录联接访问。该目录联接指向同一份数据。不要对目录联接递归清理。新检出仓库不含这些临时文件，使用以下方式。

### 一键启动后端和存储

```powershell
docker compose -f deploy/docker-compose.yml --profile app up -d --build
```

本机 3306 已占用，运行上面的命令前先设置 `$env:MYSQL_HOST_PORT = "23306"`。还可配置 REDIS_HOST_PORT、API_HOST_PORT。若只启动存储并在主机运行 Java，需要同步更改 DB_URL 和 REDIS_PORT。单独启动容器存储可运行 `docker compose -f deploy/docker-compose.yml up -d --wait`。停止容器用 `docker compose -f deploy/docker-compose.yml --profile app down`，保留数据卷。

### 使用已有存储

为本项目准备专用空库 secondhand_mall（utf8mb4），仅授予 mall 用户该库的迁移和读写权限。不要指向已有业务库。默认连接本地 3306、6379。Compose 本地测试密码为 mall_local。可设置 DB_URL、DB_USER、DB_PASSWORD、REDIS_HOST、REDIS_PORT、REDIS_PASSWORD、SERVER_PORT。更改 Compose 首次初始化密码后，已有卷不会自动更新。

```powershell
mvn -f backend/pom.xml clean package
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:WX_MOCK = 'true'
java -jar backend/mall-boot/target/mall-boot-1.0-SNAPSHOT.jar
```

启动时 Flyway 依次执行已有迁移（V1 起，当前最新 V21），后续追加迁移，不修改已执行脚本。默认 [健康检查](http://127.0.0.1:8080/actuator/health) 返回 UP。[Swagger](http://127.0.0.1:8080/swagger-ui/index.html) 已支持 Bearer 授权。

### 开发数据和检查

仅在独立开发库执行。使用 PowerShell 7 和 mysql 客户端。演示脚本可重复执行，不会重置既有数据。按实际端口设置 -P 与 -Port。

```powershell
$env:MYSQL_PWD = 'mall_local'
Get-Content -Raw -Encoding UTF8 dev/fixtures/demo.sql | mysql --no-defaults -h '127.0.0.1' -P3306 -umall --default-character-set=utf8mb4 secondhand_mall
./dev/verify-db.ps1 -Port 3306
Remove-Item Env:MYSQL_PWD
```

### 智能定价演示

仅在独立开发库执行。演示数据脚本可重复执行，完整步骤与预期结果见 [智能定价演示手册](pricing-demo.md)。

```text
Get-Content -Raw -Encoding UTF8 dev/pricing-demo.sql | mysql --no-defaults -h 127.0.0.1 -P13306 -umall --default-character-set=utf8mb4 secondhand_mall
python dev/pricing-verify.py
```

运营端登录后打开「智能定价」标签页可查看策略参数、试算三层明细、调价单与异常单、价格历史曲线与策略周报；Swagger 中 `POST /api/admin/pricing/preview` 可直接演示只读试算。

### 运营端

```powershell
npm.cmd --prefix admin-web ci
npm.cmd --prefix admin-web run build
npm.cmd --prefix admin-web run dev
```

默认访问 http://127.0.0.1:5173 ，开发代理连接 8080。自定义后端地址可在启动前设置 MALL_BACKEND，例如 http://127.0.0.1:18081 。

### 微信小程序

```powershell
npm.cmd --prefix miniapp ci
npm.cmd --prefix miniapp run dev:mp-weixin
```

在微信开发者工具中导入 miniapp/dist/dev/mp-weixin，使用测试号或填写自己的 AppID。VITE_API_BASE_URL 可在 miniapp/.env.local 配置。小程序已覆盖首页、分类、搜索、商品详情（含商品描述）、购物车、下单、订单与回收页面，「我的」支持登录、资料与地址。真实微信登录需真机联调。生产构建使用 `npm.cmd --prefix miniapp run build:mp-weixin`。

小程序页面已按「图片优先 + 缓存秒开」重做（阶段十二补强）：

- 全局 `GoodsCover` 统一渲染商品封面：优先展示后端 `mainImage` 实拍图（`lazy-load`、`aspectFill`、失败自动回退），无图或加载失败时展示按商品类型/种子生成的设计感兜底封面，不再出现空白或裂图；首页 / 分类 / 搜索 / 购物车 / 确认订单 / 订单详情 / 订单列表均展示商品图示。
- 性能：`request.ts` 新增公开读接口 TTL 缓存、并发去重与网络失败旧缓存降级；首页使用本地存储做首屏秒开占位（先展示上次内容再后台刷新）；购物车与确认订单由串行改为 `Promise.all` 并行；购物车勾选/加减/删除采用乐观更新；列表统一骨架屏、双列图卡与分页上拉加载；列表图片默认走 `GET /api/file/{id}?w=400` 缩略图（后端按档位生成并落盘缓存，体积约降 60%，未带 `w` 仍返回原图，详情页用原图），图片加载完成前保留设计兜底封面并淡入。
- 功能补全：首页轮播/分类入口/回收卡/热销与新上架；分类页左侧一级分类 + 右侧子分类筛选与商品瀑布流；搜索页热搜词、历史搜索、综合/价格排序、图书品相筛选、空态引导；商品详情页主图、品相卡片、服务保障、购物车角标与底部购买栏、分享；订单列表状态 tab 与商品缩略图（后端 `GET /api/order` 列表批量附带 `items` 摘要与 `itemCount`）；订单详情状态步骤条、金额明细、复制订单号；我的页个人中心与订单快捷入口；地址页支持下单选择地址；回收单进度步骤条与余额流水。
- 演示分类与数据：图书 6 个子类（小说/散文/文学/历史/童书/教材教辅）、服装 6 个子类（上衣/外套/裤装/裙装/鞋靴/包袋配饰），共 30 个示例商品（图书 16、服装 14），种子见 `dev/fixtures/demo.sql`。
- 本地演示图片：`dev/seed-demo-images.py` 会把 12 张演示图上传到本地后端并按 `product_code` 绑定到 30 个示例商品（仅本机演示库，校验 `MALL_API` 为本机；图片经 640×640 压缩后约 47–133KB；演示图为 AI 生成素材、仅用于本地演示，正式商品需上传实拍图）。小程序底部 tabBar 增加了自绘图标（`miniapp/src/static/tab/`）。

## 技术基线与限制

Spring Boot 3.5.16 是该系列最后一个开源版本，详见[官方公告](https://spring.io/blog/2026/06/25/spring-boot-3-5-16-available-now/)。本地演示保留 Spring Boot 3 兼容性，正式上线前需要迁移到仍受支持的版本或确认商业维护。默认数据库连接配置只供本机使用。生产拓扑见 `deploy/docker-compose.prod.yml`（Nginx 生产配置 `deploy/nginx.prod.conf`，需在 `deploy/nginx/certs/` 放入真实证书并复制 `deploy/.env.prod.example` 为 `deploy/.env.prod` 填入真实密钥后使用）。

- [模块架构](architecture.md)
- [数据模型与 ER 图](database-design.md)
- [阶段验收记录](acceptance.md)

## 阶段十一：缓存、监控、压测与生产部署

### 缓存体系与失效

- 统一封装 `CacheService`（`mall-common`）：key 前缀 `mall:cache:`；缓存清单：分类树（10min）、商品详情（5min，热点自动延长至 30min）、首页聚合（5min）、热销榜（30min）、列表/搜索（2min + 版本号整体失效）；TTL 附加 0~10% 随机抖动防雪崩，空值哨兵 60s 防穿透，详情热点按滑动窗口 QPS 探测。
- 商品发布/调价/库存预留、消耗、释放、退回发布 `ProductChangedEvent`，事务提交后由 `CacheInvalidator` 执行一次 Redis pipeline 失效（home/hot/detail + catalog 版本号递增）；回滚不失效；失效结果异步批量落 `cache_invalidation_event`，失败由定时任务按 10s×次数的退避重试（最多 5 次后 DEAD）。缓存仅用于展示，下单/支付/结算始终重新校验数据库价格与库存。
- 缓存命中率查询：以 ADMIN/OPERATOR 登录后 `GET /api/admin/ops/cache-stats`（totals/namespaces/config/hot/invalidation）；Prometheus 中可见 `mall_cache_hit_ratio{namespace}` 与 `mall_cache_requests_total`。

### 日志、指标与告警

- 全量日志带 `traceId`（`TraceIdFilter` 读取上游 `X-Trace-Id` 或生成 16 位 hex，写入 MDC 并在响应头回传）；`logs/app.log` 按天滚动保留 14 天，`logs/biz-events.log` 按天滚动保留 30 天（`AsyncAppender` 异步落盘）。
- 四类关键事件结构化 JSON 输出到 `logs/biz-events.log`：`ai_call`、`order_status`、`stock_change`、`price_change`。
- 本地/测试：`GET /actuator/health`、`/actuator/prometheus`（含 `mall_orders_total`、`mall_pay_success_rate`、`mall_ai_cost_today`、`mall_ai_daily_limit`、`mall_ai_budget_usage_ratio`、`mall_cache_hit_ratio` 等）。生产 profile 下 Actuator 仅监听独立管理端口 `MANAGEMENT_PORT`（默认 8082）且只暴露 `health,prometheus`，业务端口与 Nginx 屏蔽 `/actuator/`、`/swagger-ui/`、`/v3/api-docs`。
- 监控与告警配置：`deploy/prometheus.yml`、`deploy/alert-rules.yml`（支付成功率<95%、AI 当日成本超日限额 80%、健康检查失败等）、`deploy/grafana/`（数据源、看板供给、10 面板概览）。启动：`docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml --profile monitor up -d`。

### 数据库优化与深分页

- Flyway V12 新增 `cache_invalidation_event` 与 7 个二级索引；慢查询：`deploy/mysql/conf.d/slow.cnf`（`long_query_time=0.5`，`log_output=TABLE`）。
- 会员订单 `GET /api/order` 与管理端订单 `GET /api/admin/order` 均支持 `cursor` 游标分页（传上一页最后一条 `id`）；管理端列表改为延迟关联。列表/搜索/详情接入缓存后 50/100 并发 QPS 对比见 `docs/benchmark.md`，SQL 执行计划前后对比见 `docs/sql-optimization.md`。

### 生产部署与备份

```bash
npm --prefix admin-web ci && npm --prefix admin-web run build
cp deploy/.env.prod.example deploy/.env.prod   # 填入真实 DB/REDIS/JWT/WX*/WXPAY*/RECYCLE*/GRAFANA 密钥（禁止提交）
docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml up -d --build
docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml --profile monitor up -d   # 可选监控
```

- 生产 profile 由 `ProdGuard` 启动前强制校验：拒绝 mock 登录/支付/AI/OCR/旧系统、演示管理员口令、空/默认/开发密钥、缺少真实微信登录 `WX_APPID`/`WX_SECRET` 或真实微信支付 `WXPAY_MCHID`/`WXPAY_APPID`/`WXPAY_SERIAL_NO`/32 字节 `WXPAY_API_V3_KEY`/商户私钥文件/`https://` 回调地址、开启的 Swagger/OpenAPI 与与业务共用端口或越权暴露的 Actuator，任一项不满足直接拒绝启动。
- `backup` 容器每日执行 `deploy/backup.sh`：`mysqldump --single-transaction | gzip` + 上传图片 `tar.gz` + `sha256`，默认保留 7 天；恢复使用 `deploy/restore.sh`（隔离演练约 5 秒，RPO ≤ 24h，详见 `docs/backup-drill.md`）。
- 小程序开发使用 `.env.development`，测试使用 `.env.test`（`build:mp-weixin:test`）。正式构建前在 `miniapp/.env.production.local` 或 CI 设置 `VITE_API_BASE_URL` 为实际 HTTPS 地址。两个生产命令 `build:mp-weixin` 和 `build:mp-weixin:prod` 都会检查域名和微信 AppID，详见[发布检查单](release-checklist.md)。
- 上线审核材料（二手商品/闲置交易类目资质、出版物经营许可证、隐私协议、微信支付商户资质、ICP 备案与 request/uploadFile 合法域名）、灰度发布步骤与回滚步骤见 `docs/release-checklist.md`。

### 压测与备份恢复演练

```text
# 压测数据（可重复执行）与清理
mysql --no-defaults -h 127.0.0.1 -P13306 -umall --default-character-set=utf8mb4 secondhand_mall < dev/perf-seed.sql
python dev/perf-prep.py
node dev/bench.mjs --target list   --concurrency 50  --duration 10 --out .local/bench/after-list-c50.json
node dev/bench.mjs --target detail --concurrency 100 --duration 10 --out .local/bench/after-detail-c100.json
node dev/bench.mjs --target order  --concurrency 100 --duration 10 --out .local/bench/after-order-c100.json
mysql --no-defaults -h 127.0.0.1 -P13306 -umall --default-character-set=utf8mb4 secondhand_mall < dev/perf-cleanup.sql

# 备份 / 恢复（本地 Git Bash 示例）
DB_HOST=127.0.0.1 DB_PORT=13306 DB_USER=mall DB_PASSWORD=mall_local MYSQL_OPTS="--no-defaults" \
  BACKUP_DIR=.local/backup UPLOAD_DIR=.local/uploads bash deploy/backup.sh
```

## 阶段十二：真实渠道联调与上线准备

### 真实微信支付 APIv3 与微信登录

- `wxpay.mock=false` 启用 `WeChatPayService`（真实实现），`wxpay.mock=true`（默认/本地）保留 `MockWxPayService` 演示逻辑；完整说明与联调清单见 [docs/wxpay-v3.md](wxpay-v3.md)。
- 自行实现 APIv3 协议（零新增依赖）：请求头 `WECHATPAY2-SHA256-RSA2048` 签名（SHA256withRSA + 商户 PKCS#8 私钥）；应答与回调验签（`timestamp\nnonce\nbody\n`，按 `Wechatpay-Serial` 匹配平台证书）；`/v3/certificates` 平台证书自动下载解密并缓存 12h、未知序列号限频 60s 刷新；回调资源 AES-256-GCM 解密；回调时间戳 ±300s 防重放。
- 业务接线：JSAPI 下单 `POST /v3/pay/transactions/jsapi`（`openid` 缺失返回明确错误提示）并落库 `prepay_id`，重复支付复用支付单重新生成调起参数；`POST /api/pay/notify` 验签解密后走既有 `PayService.notify`，失败返回 HTTP 500 `{"code":"FAIL"}`；`POST /api/pay/refund-notify` 与 `RefundService.handleNotify` 处理退款结果（SUCCESS 置成功并按未发货回库/取消订单，CLOSED/ABNORMAL 置 FAILED）；另提供 `close`/`queryTradeState`/`refund` 对账所需接口。
- 微信登录 `WeChatApi` 增加 `wx.api-base`（`WX_API_BASE`）可配置，便于测试桩与沙箱；错误信息不泄漏 AppSecret。
- 配置项：`WXPAY_MCHID`、`WXPAY_APPID`、`WXPAY_SERIAL_NO`、`WXPAY_API_V3_KEY`（32 字节）、`WXPAY_PRIVATE_KEY_PATH`、`WXPAY_PLATFORM_CERT_PATH`（可选，本地证书）、`WXPAY_NOTIFY_URL`、`WXPAY_REFUND_NOTIFY_URL`、`WXPAY_API_BASE`；`deploy/secrets/` 仅挂载不入库（已加入 `.gitignore`），compose 挂载 `./secrets:/app/secrets:ro`。
- 小程序订单详情页按 `mock` 分支：真实模式调用 `uni.requestPayment`（`signType=RSA`），随后轮询 `/api/order/{id}/pay-status` 确认结果；订单列表支持“加载更多”（`size=20` + `cursor` 游标）。

### 多实例定时任务互斥

- Flyway V13 新增 `scheduled_job_lock`；`JdbcJobLock` 使用条件更新 + 唯一键插入实现数据库租约锁（`tryLock`/`unlock`，默认 owner 为主机名+随机后缀，可用 `JOB_LOCK_OWNER` 指定）；V14 修复历史上停留在 `CLOSING` 的超时关单。
- 接入任务：`pricing-daily-snapshot`、`pricing-daily-suggestions`、`pricing-weekly-report`、`order-expiry`、`cache-invalidation-retry`，单实例执行，租约过期可被其他实例抢占，避免多副本重复跑批。

### 告警通道与生产演练

- `deploy/prometheus.yml` 接入 Alertmanager；新增 `deploy/alertmanager.yml`（分组、抑制与 webhook 接收器占位）与 `alertmanager` 服务（`--profile monitor`，`127.0.0.1:9093`），真实通知网关地址待上线时替换。
- 全项目排查修复：`OrderService.expireOrders` 超时关单原先把状态置 `CLOSING` 后调用只匹配 `CREATED` 的 `releaseOrder`，订单会永久停留 `CLOSING`；已改为 `CREATED/CLOSING` 统一置 `CANCELLED`，新增 `OrderExpireTest` 2 项回归（H2），并以 Flyway V14 修复存量数据。生产 compose 的 `api` 通过 `env_file` 读取 `deploy/.env.prod`（AI 供应商密钥、OCR 凭据无需逐个登记）并显式传入 `AI_PROVIDER`/`AI_MODEL`。
- 本地与生产演练：当前全量单测 90 项通过（阶段十二时为 86 项；后续新增 `OrderExpireTest` 2 项、`OrderListSummaryTest` 2 项，另含 `WeChatPayServiceTest` 8 项、`WeChatApiTest` 5 项、`JobLockTest` 4 项、`ProdGuardTest` 5 项）；`prod` profile 缺少新配置时启动被拒并列出 `WXPAY_PRIVATE_KEY_PATH`、`WXPAY_NOTIFY_URL` 等违规项；配置齐全后启动成功并加载本地平台证书，模拟回调被验签拒绝、真实支付分支在桩不可达时返回 502 且事务回滚。结果记录见 [docs/acceptance.md](acceptance.md) 与 [docs/release-checklist.md](release-checklist.md)。

### 小程序页面与性能优化（阶段十二补强）

- 页面重做：首页（搜索入口、轮播、分类与回收入口、商品双列图卡）、分类（左栏一级分类 + 右栏子分类与商品分页）、搜索（热搜/历史/排序/品相筛选）、商品详情（主图、品相选择、服务保障、底部购买栏与购物车角标、分享）、购物车（乐观更新、售罄态、包邮/运费提示）、订单列表（状态 tab、商品缩略图、游标“加载更多”）、订单详情（状态步骤条、金额明细、复制订单号）、我的（个人中心、订单快捷入口、功能菜单）、地址（下单选择模式）、回收（列表/创建/详情步骤条/余额流水）。
- 性能体验：`request.ts` 增加公开接口 TTL 缓存、并发去重与失败降级；首页本地缓存首屏秒开；`Promise.all` 并行加载；骨架屏；列表图片懒加载、默认 400 档缩略图（`?w=400`，后端生成缓存于 `.local/uploads/thumbs/`，详情页取原图）、加载前兜底封面+淡入；无图兜底封面（`components/GoodsCover.vue`）。
- 后端契约（向后兼容）：`GET /api/order` 列表批量附带 `items`（`productId`/`type`/`title`/`image`/`quantity`）与 `itemCount`，单次 SQL 批量查询，`OrderListSummaryTest` 2 项回归。
- 管理端回收质检审核工作台：`admin-web` 新增「回收审核」tab（`RecycleWorkbench.vue`），支持按状态分组查看回收单、逐条质检（实际品相/成交价/PASS·FAIL/瑕疵说明）、完成质检生成报价、用户确认后结算入账与行情联动参考；后端新增 `GET /api/admin/recycle/orders`、`GET /api/admin/recycle/{orderId}`，质检校验加固（PASS 必填成交价、完成前须全部明细已质检），新增迁移 `V15__recycle_item_flaw_desc.sql`，回收与余额流水响应统一为 camelCase（修复小程序回收页字段空白）。
- 管理端界面可读性与按钮交互：`PricingWorkbench.vue` 重构为业务语言（状态卡 + 中文 KPI + 两步自动任务 + 中文状态/原因 + 操作确认弹窗 + 右上角提示），技术明细与策略参数归入折叠区；按钮使用独立加载态，补齐 hover/active/focus/disabled 样式；`App.vue` 导航改为品牌色分段 tab 并修复全局 `b`/`p` 样式污染。
- 验证：`mvn -f backend/pom.xml clean install` 成功（93 项单测）；`miniapp` 的 `build:mp-weixin:test` 与 `build:mp-weixin:prod` 均 `Build complete`，`vue-tsc --noEmit` 通过；`curl` 冒烟确认首页返回新图片地址（`image/jpeg` ~40KB）、`/api/order` 返回商品摘要。小程序未在真机/微信开发者工具中做像素级走查，需在开发者工具导入 `miniapp/dist/build/mp-weixin` 或运行 `dev:mp-weixin` 复验。

## 阶段十三：管理端商品管理（12-17）

平台只经营回收来的二手图书与二手服装，没有全新商品（图书品相中的 `NEW/全新` 只是二手书品相档位）。公司侧的上新、编辑、审核、上架/下架、库存盘点与分类维护统一收敛到运营端 `admin-web` 的「商品管理」tab，不另建平台；小程序仅展示 `ON_SALE` 商品。

- 运营端页面 `admin-web/src/CatalogWorkbench.vue`（`App.vue` 新增「商品管理」tab）：
  - 分类管理（折叠区）：图书/服装两个根分类及两级子分类树，支持新增子分类、改名、带确认删除；根分类不可改名/删除，有子类或被商品引用的分类拒绝删除。
  - 商品列表：按状态（待上架/在售/已下架/全部）、类型（图书/服装）、分类、关键词（标题/商品编码/ISBN/服装编码）筛选，分页展示缩略图、编码、来源、待审标记、库存与状态。
  - 商品详情工作台：展示上架检查清单 `issues`（缺主图、描述字数、分类、SKU、品相、材质、瑕疵、待审核等），可保存标题、副标题、描述、分类、主图（上传替换）、售价、划线价、图书各品相 SKU 售价、服装品牌/颜色/尺码/材质/品相/瑕疵披露；按状态提供「审核通过」「上架 / 重新上架 / 发布内容更新」「下架（行内确认）」；图书支持逐 SKU 盘点调整（增减数量 + 原因）。
- 内容版本与生效规则：修改标题/描述走既有「待审内容版本」链路（改写 `pending_*` 并生成 `MANUAL` 审核任务），只有「审核通过」后，上架/重新上架/发布内容更新才将待审标题、描述（服装含 attrs）覆盖正式字段；其余资料（分类、主图、售价、SKU 售价、服装属性/品相/瑕疵、副标题、划线价）保存即生效。详情有未保存修改时禁用审核/上架/下架并提示。
- 上架与缓存：`PublishService` 支持 `OFF_SHELF → ON_SALE` 重新上架（返回 `RESHELVED`，不再重复要求审核旧内容，但存在未批准待审修订时拦截）；`DRAFT` 首次上架返回 `PUBLISHED`；`ON_SALE` 发布已审修订返回 `CONTENT_REVISED`。发布仍校验库存、图书 `book_product`、服装 `grade`/材质/`flaw_desc`/`IN_STOCK` 及文案未核实主张。所有写操作发布 `ProductChangedEvent` 失效详情/首页/热销与目录缓存，分类写操作清 `categories` 缓存。
- 后端接口（`CatalogAdminController`，需 ADMIN/OPERATOR）：`GET /api/admin/products`（`status/type/categoryId/keyword/page/size`）、`GET /api/admin/products/{id}`、`PUT /api/admin/products/{id}`、`POST /api/admin/products/{id}/approve`、`POST /api/admin/products/{id}/publish`、`POST /api/admin/products/{id}/off-shelf`、`POST /api/admin/products/{id}/stock-adjust`、`GET|POST /api/admin/categories`、`PUT|DELETE /api/admin/categories/{id}`。
- 迁移 `V16__catalog_admin.sql`：`category.product_type`（BOOK/CLOTHING，子分类继承）；新增 `stock_adjust_log` 盘点审计表（每次调整同时写 `inventory_event`，`source_type='ADMIN_ADJUST'`）；回填历史回收结算服装 `clothing_item` 由 `PENDING` 改为 `IN_STOCK`。
- 回收入库修正：`RecycleAdminService` 服装结算入库状态改为 `IN_STOCK`（原 `PENDING` 无法通过发布校验）；入库分类不再写死 id，图书优先 ISBN 主数据分类，其次按「分类名 + 类型」匹配，最后回退该类型根分类，无分类时给出明确错误。
- 测试与验证：`mvn -B -ntp -f backend/pom.xml clean install` 成功，全量单测 **99 项**通过（新增 `CatalogAdminAuditTest` 6 项；`mall-ai` 增加 H2 test 依赖）；`admin-web` 的 `npm run build` 通过；18082 临时实例冒烟通过（V16 迁移、分类树、草稿检查清单→上传主图→保存→审核→上架 C 端可见→下架 C 端 404→重新上架恢复、图书库存 ±1 写审计与库存事件、超限/非法调整拒绝）。
- 注意：当前 18081 仍为旧构建（`/api/admin/categories` 返回 404），需在 IDEA 重新构建/重启加载 Flyway V16 与新接口；管理端本地预览：`MALL_BACKEND=http://127.0.0.1:18081 npm --prefix admin-web run dev -- --host 127.0.0.1 --port 15173 --strictPort`。未做浏览器像素级走查。后续可选：手工新建商品（当前草稿来源于回收结算与 AI 录入）、回收价格规则维护页、真实 OCR/LLM 接入。

## 阶段十四：真实上线可运营闭环（12-17）

按“真实上线可运营”标准补齐交易与资金出口：管理端能履约/售后/审提现，小程序能余额支付/申请退款/申请提现，退款处理中可补偿。

### 后端

- **管理端订单与资金**（`AdminTradeController`，ADMIN/OPERATOR；退款/提现审核仅 ADMIN）：
  - `GET /api/admin/order` 支持 `status`、`keyword`（订单号/会员昵称/手机号）、`refundStatus`、`cursor/page/size`；每行返回 `memberNickname/memberPhone/items/itemCount/trackingNo/shippedAt/refundStatus/refundNo/refundInitiator/goodsAmount/totalAmount/createdAt`。
  - `GET /api/admin/order/{id}` 返回地址快照解析、明细、最新支付记录 `pay`、退款记录 `refund`（含 `reason/initiator/remark`）。
  - `POST /api/admin/order/{id}/ship` 必填 `trackingNo`（1~80 字，否则 400「请填写物流单号后再发货」）；存在 `APPLIED/REQUESTED/PROCESSING` 退款冻结时拒绝发货；非 `PAID` 不可发货；成功后写 `shipped_by/shipped_at/tracking_no`。
  - `POST /api/admin/order/{id}/refund` 同意会员退款申请或发起整单退款；`POST /api/admin/order/{id}/refund-reject` 驳回 `APPLIED` 申请并记录 `remark`。
- **会员端**：`POST /api/order/{id}/refund-apply`（Body `reason`，要求 `PAID/SHIPPED/COMPLETED` 且无有效退款，生成 `APPLIED`）；`POST /api/order/{id}/pay-balance` 余额支付整单；`GET /api/order/{id}` 新增 `trackingNo/shippedAt/payChannel/refund{refundNo,amount,status,reason,initiator,remark,...}`。
- **余额支付** `PayService.payWithBalance`：锁订单与会员余额（`SELECT ... FOR UPDATE`），余额不足返回 409 明确提示；若存在 `PAYING` 的微信支付单且真实渠道非 mock，先 `wxPay.close(payNo)` 失败则整体拒绝；复用/更新 `pay_record` 为 `channel=BALANCE,status=SUCCESS`；扣余额并写 `balance_log(change_type='ORDER_PAY')`；订单 `CREATED→PAID`，库存 `RESERVED→CONSUMED`（图书 `locked_qty` 减、服装转 `SOLD`）。
- **退款** `RefundService`：支持 `APPLIED`（会员申请待审）→ 同意走 `REQUESTED`/渠道 → `SUCCESS`，驳回 `REJECTED`；`FAILED/REJECTED` 可重新发起（同一订单行换新 `refund_no`，存在有效退款时拦截重复申请/发货）；余额支付或 `wxPay.mock` 时直接成功并：未发货订单 `CANCELLED` + `returnStock` 回库，已支付金额 `REFUND` 流水退回会员余额；真实渠道先置 `PROCESSING` 并设 `next_check`。所有 SQL 改为 Java 侧时间参数以兼容 H2/MySQL。
- **退款补偿** `RefundCompensationJob`（`@Scheduled(fixedDelay=60s)`，`JobLock` 任务名 `refund-compensation`，租约 60s）：扫描 `REQUESTED/PROCESSING` 且到期记录；余额/mock 渠道直接成功；真实渠道调用 `WxPayService.queryRefund`（`WeChatPayService` 调 `GET /v3/refund/domestic/refunds/{refundNo}`，`MockWxPayService` 返回 `SUCCESS`），`SUCCESS` 置成功、`CLOSED/ABNORMAL` 置 `FAILED`、其他延后重试；异常 5 分钟后重试。
- **提现** `WithdrawService` + V17 新表 `withdraw_request`：`POST /api/recycle/withdraw`（金额 `1.00~50000.00` 且最多两位小数，`accountType` 为 `WECHAT/ALIPAY/BANK`，账号 2~150 字）提交即扣减余额并写 `WITHDRAW` 流水；`GET /api/recycle/withdraws` 查最近 50 条；`GET /api/admin/withdraws?status=&page=&size=`；`POST /api/admin/withdraws/{id}/approve|reject`（仅 ADMIN，置 `PAID` 或 `REJECTED` 并退回余额、写 `ADJUST` 流水，重复处理返回 409）。
- `GET /api/recycle/balance/logs` 返回 `id/changeType/amount/balanceAfter/refNo/remark/createdAt`。
- `CatalogAdminService.compileIssues` 对上架检查清单补充「来源尚未入库确认」提示（草稿 `inbound_status != CONFIRMED` 时上架前提醒先完成内容审核入库确认）。
- 迁移 `V17__trade_balance_closure.sql`：`refund_record` 增加 `reason/initiator/remark`；新增 `withdraw_request` 表（`REQUESTED/PAID/REJECTED`、操作人/备注/处理时间、金额约束与索引）。

### 管理端与小程序

- `admin-web/src/OrderWorkbench.vue` + `App.vue` 新 tab「订单与资金」：双区块「订单履约 / 提现审核」；订单按状态、待审退款、关键词筛选与分页，详情展示状态、退款申请/处理中提示、地址、支付信息、明细、金额；发货输入物流单号；同意退款、驳回申请、发起整单退款均二次确认；提现按状态筛选并分页、展开行看账号信息、确认已打款/驳回并退回余额。
- `miniapp/src/pages/order/detail.vue`：展示物流信息（单号可复制、发货时间）、支付方式（余额/微信）、退款进度卡（申请中/处理中/已退款/已驳回/失败等文案与原因/驳回原因）；`CREATED` 且余额足够时可选余额支付；`PAID`/`SHIPPED`/`COMPLETED` 可申请退款（填原因）；`SHIPPED` 可确认收货。
- `miniapp/src/pages/recycle/balance.vue`：顶部余额支持展开提现表单（金额、微信/支付宝/银行卡、收款账号、二次确认）与提现记录（状态、备注/驳回原因）；流水展示新增的 `ORDER_PAY/REFUND/ADJUST/WITHDRAW/RECYCLE_SETTLE` 类型及备注。

### 测试与验证

- `mvn -B -ntp -f backend/pom.xml clean install` 成功，全量单测 **108 项**通过（mall-auth 5、mall-trade 16、mall-recycle 24、mall-ai 51、mall-boot 12）。新增 `TradeClosureTest` 4 项（订单列表/详情/发货与物流可见、会员退款申请-驳回-重申-同意回库存与余额、余额不足与真实渠道关单失败、真实渠道退款 PROCESSING 补偿与 FAILED 重试）、`WithdrawServiceTest` 4 项（申请/打款、驳回退回、参数校验、列表隔离与流水）、`CatalogAdminAuditTest` 1 项（未入库确认提示）。
- `npm --prefix admin-web run build` 通过；`npm --prefix miniapp run build:mp-weixin:test` 构建通过。
- 18082 临时实例冒烟（加载 V17）：管理端/会员登录；余额 200.00 下单 A 余额支付（扣 17.00、`ORDER_PAY` 流水、库存消耗）、管理端列表（订单号/昵称/状态）与详情、会员退款申请 `APPLIED`、管理端 `refundStatus=APPLIED` 过滤、空单号发货 400 与退款冻结发货 409、驳回 `REJECTED` 且余额不变、重申后同意退款 `SUCCESS`（订单取消、余额退回、`REFUND` 流水、库存恢复、重复退款幂等）；订单 B 余额支付、发货填单号、会员详情看到单号与发货时间、重复发货 409、确认收货 `COMPLETED`、已收货订单申请退款与驳回；提现 50.00 申请扣款 + 校验 + 列表，驳回退回余额与 `ADJUST` 流水，再申请 20.00 审核 `PAID` 且不可重复处理；会员访问管理端订单/提现 403；`scheduled_job_lock` 已出现 `refund-compensation` 租约行。冒烟数据与 18082 进程、临时脚本/日志已清理。
- 注意：18081 需在 IDEA 重启加载 V16+V17 与新接口；小程序需在微信开发者工具重新编译 `miniapp/dist/build/mp-weixin`（或运行 `dev:mp-weixin`）。真实微信支付/退款仅通过本地桩与单测验证，未联调真实商户号；管理端与小程序页面未做浏览器/真机像素级走查。

### 阶段十四补充：小程序体验与合规完善

- **首次启动隐私提示**：`pages/index.vue` 首次启动弹出协议提示，同意后记录本地标记（`mall-privacy-agreed`）；取消则跳转协议页，协议页底部也可点击「我已阅读并同意」完成确认。
- **新增页面**：`pages/help.vue`「帮助与客服」（常见问题手风琴、品相分级说明、`open-type="contact"` 在线客服按钮及协议入口）；`pages/agreement.vue`「用户协议 / 隐私政策」双 tab（支持 `?type=terms|privacy`，含用户协议 10 节、隐私政策 8 节及同意按钮）；`pages.json` 注册并在「我的」菜单增加对应入口。
- **购物车**：新增全选/取消全选、批量删除所选、失效（售罄）商品提示与一键清除；底部结算件数与勾选数量实时同步。
- **收货地址**：新增「一键导入微信收货地址」（`uni.chooseAddress`，在 `manifest.json` 的 `mp-weixin.requiredPrivateInfos` 声明 `chooseAddress`），自动校验手机号并保存；授权拒绝或环境不支持时给出明确提示，仍可手动填写。
- **待支付倒计时**：订单确认后 30 分钟内有效，订单详情与订单列表显示支付剩余时间；超时后自动刷新状态；订单列表支持下拉刷新与上拉加载更多。
- **分享**：商品详情开启分享给好友与朋友圈（`onShareAppMessage` / `onShareTimeline`，标题去除品相前缀并截断过长文案）。
- **商品售罄**：`ProductService.detail` 新增 `soldOut` 字段（图书按 SKU 合计库存、服装按 `clothing_item.status`），服装孤品售出后详情正确显示「已售罄」并禁用购买；`OrderService.list` 新增 `expiresAt` 字段供列表倒计时。
- 验证：`miniapp` 的 `vue-tsc --noEmit` 与 `build:mp-weixin:test` 通过；后端 `mvn clean install` 全量 **108 项**单测通过（`OrderListSummaryTest` 增加 `expiresAt` 断言）；18082 临时实例实测 `/api/product/11` 返回 `soldOut`、`/api/order` 返回 ISO 格式 `expiresAt`，进程与日志已清理。

### 会员收藏、浏览足迹与相似推荐

- **迁移 `V18__member_favorite_history.sql`**：新增 `member_favorite`（`member_id + product_id` 主键，收藏时间）与 `browse_history`（`member_id + product_id` 主键，`viewed_at`、`view_count`）两张表，外键关联 `member`/`product`，均带查询索引。
- **后端接口**（`mall-product`，`FavoriteController` + `MemberEngagementService`）：
  - 收藏：`GET /api/favorite?page=&size=`（含商品卡片价格/库存/售罄口径、`available` 是否在售、`favoritedAt`，软删除商品过滤，已下架保留并标 `available=false`）；`GET /api/favorite/status?productId=`；`POST /api/favorite/{productId}`（幂等）；`DELETE /api/favorite/{productId}`（幂等）。不存在/已删除商品收藏返回 404。
  - 足迹：`POST /api/history/{productId}`（同商品去重、刷新 `viewed_at`、`view_count+1`，并发插入冲突转更新）；`GET /api/history?page=&size=`（`viewedAt`、`viewCount`、`available`）；`DELETE /api/history/{productId}`（单条移除）；`DELETE /api/history`（清空当前会员全部足迹）。
  - 相似推荐：`GET /api/product/{id}/recommendations`（公开接口，加入 `AuthConfig.PUBLIC_PATHS`；同分类优先、按 `sales_count/published_at` 排序，过滤售罄/下架/删除/自身，最多 6 件；缓存键内嵌 catalog 版本，TTL 2 分钟）。
  - 所有收藏/足迹接口仅限 `MEMBER` 登录访问，按 `user.id()` 隔离。
- **小程序**：
  - 新增 `pages/favorites.vue`「我的收藏」（列表、取消收藏二次确认、已售罄/已下架标记、下拉刷新与上拉加载）与 `pages/history.vue`「浏览足迹」（浏览时间与次数、单条移除、清空全部二次确认、下拉刷新与分页）；`pages.json` 注册；`mine.vue` 菜单新增「我的收藏」「浏览足迹」。
  - `goods/detail.vue`：主图右上角收藏按钮（未登录提示登录，登录后切换收藏状态）；进入页面自动记录浏览足迹（静默失败不打扰）；底部新增「相似好物」双列推荐（点击 `redirectTo` 切换详情）。
- **测试**：新增 `backend/mall-product/src/test/java/cn/shiguang/product/MemberEngagementTest.java` 4 项（收藏幂等与会员隔离/已下架标记与已删除拒绝、收藏分页与软删除过滤、足迹累加/单条移除/清空/会员隔离、推荐同分类优先/销量排序/售罄与下架过滤/上限 6 条）；`mall-product/pom.xml` 增加 `spring-boot-starter-test` 与 H2 测试依赖。
- **验证**：后端全量 `mvn clean install` **112 项**单测通过（新增 4 项）；`miniapp` 的 `vue-tsc --noEmit` 与 `build:mp-weixin:test` 通过；18082 临时实例（Flyway 应用 V18）冒烟：匿名访问推荐正常且排除自身/售罄、匿名访问收藏/足迹 401、登录后收藏/重复收藏幂等、收藏列表字段与时间、不存在商品 404、足迹重复浏览累加计数、单条移除与清空、取消收藏幂等；冒烟数据（`member_favorite`/`browse_history` 清零）、脚本、日志与进程已清理。
- **已知注意**：MySQL JDBC 返回 `DATETIME` 为 `LocalDateTime`（H2 为 `Timestamp`），收藏/足迹时间字段按 `Object` 透传序列化，避免强转；`miniapp` 的 `build:mp-weixin:test` 输出到 `dist/build/mp-weixin`，`dev:mp-weixin` 输出到 `dist/dev/mp-weixin`，微信开发者工具导入哪个目录就需同步刷新对应产物（本轮两个目录均已刷新为 18 个页面）。

### 小程序运营位配置（阶段十六）

- **迁移 `V19__ops_content.sql`**：新增 `ops_banner`（标签/主标题/副标题/行动文案/配色/跳转路径/Tab 标记/排序/启用）、`ops_notice`（公告内容/排序/启用）、`ops_hot_keyword`（热搜词唯一/排序/启用）三张表，并写入与原小程序写死内容一致的默认 Banner（3 条）、公告（1 条）与热搜词（6 个）。
- **后端**（`mall-product`：`OpsService`、`OpsContentController`、`OpsContentAdminController`；命名避开已有运维接口 `cn.shiguang.ops.OpsController` 的 bean 名）：
  - 公开接口 `GET /api/ops/content`（加入 `AuthConfig.PUBLIC_PATHS`，匿名可读）：只返回启用项，按 `sort, id` 升序，结构 `{ banners: [{ id, tag, title, subtitle, cta, tone, linkUrl, tab }], notices: [{ id, content }], hotKeywords: [...] }`；缓存键 `ops:v{ops 版本}`，TTL 3 分钟；管理端任何变更递增 `ops` 版本立即失效。
  - 管理端接口（`@NeedLogin({"ADMIN","OPERATOR"})`）：`GET /api/admin/ops/content` 返回含停用项的全部配置；Banner `POST/PUT/DELETE /api/admin/ops/banners[/{id}]`；公告 `POST/PUT/DELETE /api/admin/ops/notices[/{id}]`；热搜词 `POST/PUT/DELETE /api/admin/ops/hot-keywords[/{id}]`。既有 `GET /api/admin/ops/cache-stats` 保持不变。
  - 校验：Banner 标签≤40/标题≤80/副标题≤160/行动文案≤40 字，配色仅 `b-green/b-clay/b-ink`，跳转路径须以 `/pages/` 开头且不得含空白或 `..`，`tab=true` 时仅允许 `/pages/index`、`/pages/category`、`/pages/mine`；公告 1~200 字；热搜词 1~40 字且全局唯一（重复返回 409）；排序 0~9999；非法参数 400、记录不存在 404。
- **管理端**：新增 `admin-web/src/OpsWorkbench.vue` 与 `App.vue` 的「运营配置」tab（`ADMIN/OPERATOR` 均可用）：首页 Banner / 公告栏 / 热门搜索词三个分区，支持新增、编辑、启用停用、删除（二次确认）、排序与更新时间查看，并展示跳转路径与配色提示。
- **小程序**：`utils.ts` 增加 `OpsBanner/OpsNotice/OpsContent` 类型、`OPS_PATH` 与默认兜底数据；`index.vue` 从 `/api/ops/content` 读取 Banner 与公告（公告栏位于搜索框下方，多条自动纵向轮播；接口失败时使用缓存或默认值；无启用 Banner 时不渲染轮播）；`search.vue` 从同一接口读取热门搜索词（失败时回退默认 `HOT_KEYWORDS`）。
- **测试与验证**：新增 `backend/mall-product/src/test/java/cn/shiguang/product/OpsContentTest.java` 3 项（公开内容仅启用项并按 sort 排序、Banner 增删改与全部参数校验、公告/热搜词增删改与唯一性 409）；后端全量 `mvn clean install` **115 项**单测通过（mall-auth 5、mall-product 7、mall-trade 16、mall-recycle 24、mall-ai 51、mall-boot 12）。`admin-web` 的 `npm run build` 与小程序 `vue-tsc --noEmit`、`build:mp-weixin:test` 通过，`dist/build/mp-weixin` 与 `dist/dev/mp-weixin` 均已同步刷新。18082 临时实例（Flyway 应用 V19）冒烟：公开默认数据、匿名 401/会员 403/管理员可读、新增 Banner 后公开接口立即看到（ops 版本缓存失效）、非法参数 400（空标签/非法配色/外链/非 Tab 路径配 tab/负排序）、不落库、更新/停用/删除与 404、公告与热搜词 CRUD、重复热搜词 409、结束时数据恢复为默认 3/1/6 条；临时脚本、日志与进程已清理。
- **注意**：18081 需在 IDEA 重启以加载 V19 与新接口；小程序需在微信开发者工具重新编译（`dist/dev/mp-weixin` 或 `dist/build/mp-weixin`）；管理端 15173 需重启/重新构建查看「运营配置」页。未做浏览器/真机界面走查。
