# 发布检查单（阶段十一/十二）：生产配置、小程序审核材料、灰度与回滚

> 阶段十二补充：微信支付 V3 真实实现已落地（配置、测试、联调清单见 [`docs/wxpay-v3.md`](wxpay-v3.md)）；定时任务通过数据库租约锁 `scheduled_job_lock`（Flyway V13）实现多实例互斥；Alertmanager 配置与 compose `monitor` profile 已随附（通知网关仍为占位）。全项目排查补充：Flyway V14 修复超时关单停留在 `CLOSING` 的缺陷（代码 + 回归测试 + 存量数据），`api` 容器通过 `env_file` 读取 `deploy/.env.prod` 以注入 AI/OCR 密钥变量。

> 适用于 `secondhand-mall-prod` 拓扑（`deploy/docker-compose.prod.yml`）。本地演练已验证项标注「本地演练通过」；依赖真实云资源/微信后台的项标注「上线前由运维/运营确认」。

## 1. 生产配置与安全基线（已本地演练通过）

### 1.1 配置守卫 ProdGuard（强制）

`SPRING_PROFILES_ACTIVE=prod` 时，`ProdGuard`（`EnvironmentPostProcessor`，在任何 Bean 创建之前执行）会校验最终生效配置，任一项违规立即终止启动并一次列出全部违规项：

- 拒绝 `wx.mock=true`、`wxpay.mock=true`、`ai.mock=true`、`ai.ocr.mock=true`、`recycle.external.mock=true`（模拟登录/支付/LLM/OCR/旧系统）；
- 拒绝 `DEMO_ADMIN_PASSWORD` / `demo.admin.password`（演示管理员）；
- 拒绝空/短于 32 位/含 `dev-only` 的 `JWT_SECRET`；
- 拒绝空或 `mall_local` 的数据库口令；
- 拒绝空 `REDIS_PASSWORD`；
- 拒绝 `springdoc.api-docs.enabled=true` / `swagger-ui.enabled=true`；
- 拒绝 Actuator 与业务共用端口或暴露 `health,prometheus,info` 之外端点；
- **阶段十二新增**：`wx.mock=false` 时要求 `WX_APPID`/`WX_SECRET` 非空；`wxpay.mock=false` 时要求 `WXPAY_MCHID`/`WXPAY_APPID`/`WXPAY_SERIAL_NO` 非空、`WXPAY_API_V3_KEY` 为 32 字节、`WXPAY_PRIVATE_KEY_PATH` 非空、`WXPAY_NOTIFY_URL` 为 `https://` 开头。

本地演练实测（`java -jar mall-boot.jar --spring.profiles.active=prod`，2026-12-16）：

- 缺省/弱配置启动失败（exit=1），输出 `生产配置安全校验未通过…` 并逐条列出：JWT、数据库密码、Redis 密码；人为注入 mock/演示口令/dev 密钥/`metrics,env` 暴露后共列出 11 条违规。
- 缺 `WXPAY_PRIVATE_KEY_PATH` / `WXPAY_NOTIFY_URL` 时启动失败（exit=1），列出：`生产真实微信支付必须配置 WXPAY_PRIVATE_KEY_PATH（商户 API 证书私钥文件）`、`WXPAY_NOTIFY_URL 必须为 https 公网回调地址`。
- 填齐合规配置（含测试自签证书挂载、`WXPAY_API_BASE` 指向未监听端口模拟渠道不可达）后启动成功，行为符合预期：
  - 启动日志 `已从本地加载微信支付平台证书 1 张`（证书加载成功，真实 `WeChatPayService` 生效）；
  - 业务端口 `18090` 上 `/actuator/health`、`/actuator/prometheus`、`/actuator/env`、`/v3/api-docs`、`/swagger-ui/index.html` 全部 **404**；
  - 独立管理端口 `18092` 仅 `/actuator/health`、`/actuator/prometheus` 为 200，`/actuator/metrics`、`/actuator/env`、`/actuator/beans`、`/v3/api-docs` 均 404；
  - `POST /api/auth/login {"code":"local"}` → `{"code":50002,"message":"微信服务暂时不可用"}`（真实微信登录未配置/失败，不降级模拟）；
  - `POST /api/pay/notify` 模拟 JSON（无签名头）→ HTTP 500 `{"code":"FAIL","message":"微信支付回调缺少报文或签名头"}`；伪造签名头（旧时间戳）→ HTTP 500 `{"code":"FAIL","message":"微信支付回调时间戳超出允许范围"}`；
  - `POST /api/pay/refund-notify` 空报文 → HTTP 500 `{"code":"FAIL","message":"微信支付回调缺少报文或签名头"}`；
  - 演示管理员 `local-admin` 登录失败（`10002`），生产无演示账号；
  - 持会员令牌调用 `POST /api/order/{id}/pay` → `502 {"code":50002,"message":"微信支付服务暂时不可用"}`（真实渠道不可达时明确报错，不返回模拟支付参数；事务回滚，订单保持 `CREATED`、`pay_record` 无新增）。

> 结论：生产配置拒绝模拟登录、模拟支付、演示接口与默认密钥；管理与监控入口受限（独立内网端口 + Nginx 对 `/actuator/`、`/swagger-ui/`、`/v3/api-docs` 返回 404）；真实微信支付 APIv3 已实现并经自签证书单测与隔离实例演练，但**尚未使用真实商户凭据完成联调**——真实微信登录/支付联调、旧系统对账、真实故障恢复演练仍属「未验证/演示通过」项，见 `docs/acceptance.md` 与 `docs/wxpay-v3.md` §5。

### 1.2 环境变量与密钥

1. 复制 `deploy/.env.prod.example` 为 `deploy/.env.prod`（已被 `.gitignore` 忽略，**禁止提交**），逐项替换 `CHANGE_ME_*`：
   - `DB_PASSWORD`（强口令）、`DB_POOL_SIZE`（默认 30）
   - `REDIS_PASSWORD`（必填；Redis 以 `--requirepass` + AOF 启动）
   - `JWT_SECRET`（`openssl rand -hex 32`，≥32 位随机）
   - `WX_APPID` / `WX_SECRET`（小程序真实 AppID/Secret）
   - `WXPAY_MCHID` / `WXPAY_APPID` / `WXPAY_API_V3_KEY`（32 字节）/ `WXPAY_SERIAL_NO`（商户证书序列号）
   - `WXPAY_PRIVATE_KEY_PATH`（默认 `/app/secrets/apiclient_key.pem`）/ `WXPAY_PLATFORM_CERT_PATH`（可选，默认 `/app/secrets/platform_cert.pem`）/ `WXPAY_NOTIFY_URL` / `WXPAY_REFUND_NOTIFY_URL` / `WXPAY_API_BASE`
   - `RECYCLE_BOOK_DATA_URL` / `RECYCLE_BOOK_DATA_SIGN_KEY` / `RECYCLE_RECYCLE_SYSTEM_URL`
   - `GRAFANA_USER` / `GRAFANA_PASSWORD`（monitor profile）
2. 密钥由部署平台/密钥管理注入，不写入镜像、不落仓库；`.local/`、`logs/`、`.env.prod`、`deploy/secrets/` 均由 `.gitignore` 忽略。商户私钥 `apiclient_key.pem` 放入 `deploy/secrets/`（compose 只读挂载到 `/app/secrets`，建议目录 `700`、文件 `600`）。
3. 生产 profile 关键差异（`application-prod.yml`）：`wxpay.mock=false`（`WeChatPayService` 真实 APIv3：启动校验商户参数/私钥/回调地址，未配置完整直接拒绝启动）、`wx.mock=false`（`WeChatApi` 可配 `wx.api-base`）、`ai.mock=false`、`ai.ocr.mock=false`、`recycle.external.mock=false`（`ExternalMarketPriceService` 返回 null，不编造行情）、`ai.mock=false` 下行情适配器不模拟；`springdoc` 关闭；`management.server.port=8082` 独立端口；文件目录 `/app/uploads`。

### 1.3 构建与启动

```bash
# 1) 运营端静态资源（Nginx 挂载 ../admin-web/dist）
npm --prefix admin-web ci && npm --prefix admin-web run build

# 2) 构建并启动生产拓扑（mysql/redis/api/backup/nginx；仅 nginx 对外 80/443）
cp deploy/.env.prod.example deploy/.env.prod   # 填入真实值
docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml up -d --build

# 3) 可选：监控面板（Prometheus + Grafana，均只绑定宿主机 127.0.0.1:9090 / 127.0.0.1:3000）
docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml --profile monitor up -d

# 4) 离线校验（本机 Docker 守护进程未启动，仅完成 config -q 校验）
docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml config -q
```

- 后端 `deploy/Dockerfile`：多阶段构建（Maven 依赖层优先 COPY 各模块 pom 做 `dependency:go-offline` 缓存 + `spring-boot:layertools extract` 分层：`dependencies` / `spring-boot-loader` / `snapshot-dependencies` / `application`，业务代码变更只重建最后一层）；运行镜像 `eclipse-temurin:17-jre`，非 root `app` 用户，`/app/uploads`、`/app/logs` 目录，`TZ=Asia/Shanghai`，`ENTRYPOINT` 使用 `JarLauncher`。
- 健康检查与重启：`api` 容器 `healthcheck` 访问 `127.0.0.1:8082/actuator/health` 匹配 `"status":"UP"`（`start_period: 60s`），`restart: unless-stopped`，`depends_on` MySQL/Redis `service_healthy`；Nginx `/healthz` 返回 200。
- Nginx（`deploy/nginx.prod.conf`）：80→443 跳转 + ACME 验证路径 + `/healthz`；443 证书占位 `/etc/nginx/certs/fullchain.pem`、`/etc/nginx/certs/privkey.pem`（将真实证书/中链放到 `deploy/nginx/certs/`，目录不入库）；TLS1.2/1.3；gzip；`/assets/` 30 天 immutable；SPA `try_files`；`/uploads/` 映射上传卷（拒绝脚本后缀）；`/api/` 反向代理到 `api:8080` 透传 `X-Real-IP`、`X-Forwarded-For/Proto`、`Host`（后端 `server.forward-headers-strategy: framework`），60s 超时；`/actuator/`、`/swagger-ui/`、`/v3/api-docs` 返回 404。
- 备份：`backup` 服务挂载 `deploy/backup.sh` 与 `db_backup` 卷、`uploads` 只读卷，容器内每 24h 执行（失败写 `backup.log`），保留 7 天；详见 `docs/backup-drill.md`。

### 1.4 监控与告警部署说明

- `deploy/prometheus.yml`：`scrape_interval: 15s`，job `secondhand-mall` 抓取 `api:8082/actuator/prometheus`，加载 `alert-rules.yml`；`alertmanagers` 指向 `alertmanager:9093`（阶段十二）。
- `deploy/alertmanager.yml` + compose `monitor` profile 的 `alertmanager` 服务（`prom/alertmanager:v0.27.0`，仅绑定 `127.0.0.1:9093`）：按 `alertname`/`severity` 分组，`critical` 重复间隔 1h、其余 4h；默认接收方为 Webhook 占位 `http://host.docker.internal:5001/alert/webhook`，上线前替换为企业微信/钉钉/飞书机器人中转网关（或改 `email_configs`/`wechat_configs`）。修改后 `docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml --profile monitor restart alertmanager`。
- `deploy/grafana/provisioning/`：数据源 `prometheus`（`http://prometheus:9090`）；仪表盘「拾光集 / secondhand-mall-overview」含 10 个面板（订单创建 QPS、支付成功率、支付成功/失败 QPS、AI 当日成本与日限额、AI 预算使用率、缓存命中率（按命名空间）、缓存请求 QPS hit/miss、实例存活 `up` + HTTP P95、JVM 堆、HikariCP 活跃连接）。
- `deploy/alert-rules.yml` 规则（阈值按需求设定）：

| 告警 | 表达式 | 持续 | 级别 |
|---|---|---|---|
| `MallPaySuccessRateLow` | `mall_pay_success_rate < 0.95` | 2m | warning |
| `MallAiCostOverDailyBudget80` | `mall_ai_daily_limit > 0 and (mall_ai_cost_today / mall_ai_daily_limit) > 0.8` | 5m | warning |
| `MallHealthCheckFailed` | `up{job="secondhand-mall"} == 0` | 1m | critical |
| `MallContainerUnhealthy`（附加） | `container_health_status{name=~".*secondhand-mall.*"} == 0` | 1m | critical |

- 告警通知部署方式（三选一；文件均已随附，真实通知网关/通道尚未联调，标注「配置就绪、演示通过」）：
  1. 随附方案：`--profile monitor` 同时启动 `alertmanager`（读取 `deploy/alertmanager.yml`），将其中 Webhook 地址替换为真实通知网关后重启即可；Prometheus 已配置 `alertmanager:9093`；
  2. 由公司现有 Prometheus Operator/统一监控抓取 `api:8082` 并导入同名规则与 Alertmanager 路由；
  3. 最小化：Grafana 告警（Grafana 11 内置 alerting 读取 Prometheus 数据源），在界面按上表表达式创建 Contact point。
- 注：`MallContainerUnhealthy` 依赖 cAdvisor 的 `container_health_status` 指标，未部署 cAdvisor 时该规则不会触发（不影响其余三条）。

## 2. 小程序审核材料要点

### 2.1 主体与类目资质

- 小程序主体：企业/个体工商户（个人主体不能开通二手交易/支付相关能力）。
- 类目选择：**「二手商品/闲置交易」**（或微信现行类目名「电商平台/二手交易」及对应细分类目）；按实际经营范围选择图书、服装鞋帽等子类。
- 资质材料（以微信公众平台最新要求为准，通常需要）：
  - 营业执照（经营范围含二手商品/再生资源/图书零售/服装销售等对应项）；
  - 若涉及**图书**销售：需《出版物经营许可证》（或网络发行备案）；二手书属于出版物，审核时通常核验；
  - 「回收」相关页面（旧书/旧衣回收）如涉及经营范围表述，需与营业执照一致，避免被判定为超出类目；
  - 自营模式说明：平台自营回收与销售，非多商户撮合平台；若后续开放第三方商家，需增补平台类目资质；
  - 小程序备案：按工信部要求完成小程序 ICP 备案（与域名备案主体一致）。
- 微信支付商户资质：
  - 申请微信支付商户号（经营类目与小程序类目一致），绑定小程序 AppID；
  - 申请 API V3 密钥、下载商户 API 证书（得到证书序列号 `WXPAY_SERIAL_NO`）、配置 `WXPAY_MCHID/WXPAY_APPID/WXPAY_API_V3_KEY`；
  - 代码已完成 V3 JSAPI 下单、`wx.requestPayment` 参数签名、回调/退款回调验签与 AES-GCM 解密、平台证书下载缓存与轮换刷新、查单/关单/退款申请（见 [`docs/wxpay-v3.md`](wxpay-v3.md)）；**上线前必须使用真实商户号/证书/APIv3 密钥按 `docs/wxpay-v3.md` §5 完成真实支付与退款联调**，模拟支付仅限本地/测试演示。

### 2.2 隐私协议与用户信息

- 在微信公众平台配置《用户隐私保护指引》，并在小程序内首次进入/触发采集前通过 `wx.requirePrivacyAuthorize` 弹出隐私协议；未同意前不调用登录与上传。
- 需声明收集的信息与用途：
  - 微信登录标识（openid/unionid）、昵称/头像（如展示）：用于账号注册与登录；
  - 收货地址、收货人姓名、手机号：用于订单履约与售后；
  - 上传的图片（回收图书/服装照片、头像等）：用于 AI 识别估价与商品展示（服务端已做 JPEG/PNG 校验与 EXIF 剥离）；
  - 订单与支付信息：用于交易、退款、对账；
  - 设备/日志信息（traceId、访问日志）：用于安全与故障排查，按最小必要保存。
- 提供隐私政策入口（「我的」页面）、账号注销/删除路径、客服联系方式；第三方共享说明（微信支付、云 OCR/LLM 服务商、物流）。
- 数据出境评估：如使用境外 LLM/OCR 供应商需单独评估并披露（当前 AI 供应商可配，国内部署优先选境内服务商）。

### 2.3 域名备案、HTTPS 与合法域名

- API 域名：`api.shiguang.example.com`（生产 `/api` 与上传接口同域，见 `miniapp/.env.production`）；需已完成 **ICP 备案**（与小程序主体一致）、**HTTPS（TLS1.2+，有效受信证书，不支持 IP/端口/未备案域名）**。
- 在微信公众平台「开发管理 → 开发设置 → 服务器域名」配置：
  - `request 合法域名`：`https://api.shiguang.example.com`（以及测试环境域名按需）；
  - `uploadFile 合法域名`：`https://api.shiguang.example.com`（图片上传）；
  - `downloadFile 合法域名`：`https://api.shiguang.example.com`（若商品图片/上传资源由同域 Nginx `/uploads/` 提供，需加入；如后续迁 CDN，加入 CDN 域名）。
- 域名白名单在灰度/审核版本生效前配置完成；证书到期前 30 天续期并验证（可配 ACME 自动续期到 `deploy/nginx/certs/`）。
- 小程序内 `wx.uploadFile` 的字段名、返回结构与后端 `/api/file/upload` 保持一致；生产 `VITE_LOCAL_LOGIN=false`，不允许本地模拟登录（代码仅 `.env.development` 开启 `VITE_LOCAL_LOGIN=true`）。

### 2.4 小程序环境切换与提审包

| 模式 | 命令 | 环境变量文件 | API 地址 | 本地模拟登录 |
|---|---|---|---|---|
| 开发（本机） | `npm --prefix miniapp run dev:mp-weixin` | `.env.development`（可被不入库的 `.env.development.local` 覆盖） | `http://127.0.0.1:18081` | `true` |
| 测试/预发 | `npm --prefix miniapp run build:mp-weixin:test` | `.env.test` | `https://test-api.shiguang.example.com` | `false` |
| 生产提审 | `npm --prefix miniapp run build:mp-weixin:prod` | `.env.production.local` 或 CI | `VITE_API_BASE_URL` 必填，使用已备案 HTTPS 地址 | `false` |

在 `miniapp/.env.production.local` 配置 `VITE_API_BASE_URL=https://<实际域名>`，将尖括号及其内容替换为正式域名。缺少配置、HTTP 地址和示例域名会中止生产构建。测试和生产共用输出目录，只导入当次构建成功的产物。

核对 `miniapp/project.config.json` 和 `miniapp/src/manifest.json` 的微信 AppID。产物 `dist/build/mp-weixin/project.config.json` 中的 `appid` 应与后端 `WX_APPID`、`WXPAY_APPID` 一致，`request.js` 应指向正式 API。生产后端还须填写 `WXPAY_NOTIFY_URL` 和 `WXPAY_REFUND_NOTIFY_URL`，分别指向支付、退款的 HTTPS 回调接口。

### 2.5 审核提交清单（提审前逐项确认）

- [ ] 类目、资质、小程序备案、微信支付商户绑定完成；真实支付/登录已按 `docs/wxpay-v3.md` §5 联调通过（含支付回调、退款回调、真实微信登录）。
- [ ] 隐私协议弹窗与《用户隐私保护指引》配置一致；注销/删除入口可用。
- [ ] 体验版全流程走通：浏览/搜索/详情 → 加购 → 下单 → 支付 → 订单 → 回收估价 → 上传图片 → 我的/地址。
- [ ] 测试数据清理：不出现「压测/演示/BENCH」等测试商品与测试账号；首页、搜索、详情内容合规（AI 生成内容已人工审核发布，无敏感词）。
- [ ] 小程序无未开放/空白页面，无死链；Android/iOS 真机预览正常。
- [ ] 提供审核备注：测试路径、测试账号（如需要）、自营二手商品说明、图书资质说明；如审核期间需登录，提供可用的测试会员/验证码说明（真实微信登录无需提供密码）。

## 3. 灰度发布步骤

1. **发布前**：
   - 确认 CI/本地 `mvn -f backend/pom.xml clean package` 全量单测通过、`admin-web` 构建通过、小程序对应环境构建通过；
   - 在变更窗口前执行一次手工备份并校验：`docker compose -f deploy/docker-compose.prod.yml exec -T backup /bin/sh /scripts/backup.sh`，确认 `db-*.sql.gz`、`uploads-*.tar.gz`、`*.sha256` 生成且 `sha256sum -c` 通过；
   - 核对 `deploy/.env.prod` 的密钥/域名/证书；确认 `ProdGuard` 会在配置不合规时直接拒绝启动（可作为上线门禁）；
   - 数据迁移只追加新版本。当前 Flyway 脚本到 V21，空库实际执行 20 个脚本，版本号不连续。不要修改已经执行过的脚本。
2. **部署新版本（先预发后生产）**：
   - 在测试/预发环境用 `test` 环境变量 + 测试小程序包验证全流程与关键接口（列表/详情/登录/下单/支付回调/回收/管理端登录/ops 缓存统计）；
   - 生产执行 `docker compose --env-file deploy/.env.prod -f deploy/docker-compose.prod.yml up -d --build api`（或全量 up -d），观察 `docker compose ps` 健康状态与 `curl -fsS http://127.0.0.1:8082/actuator/health`（容器内）；
   - 冒烟检查（经 Nginx）：首页/列表/搜索/详情正常；登录下单支付（真实渠道开通后，验证 `/api/pay/notify` 返回 200 `SUCCESS`、订单变 PAID、库存 CONSUMED）；退款及 `/api/pay/refund-notify`；`/api/admin/*` 正常；业务端口 `/actuator/*`、`/v3/api-docs` 为 404；检查 `logs/biz-events.log` 有结构化事件、日志带 traceId；`scheduled_job_lock` 中定时任务行按调度时间更新。
3. **观察期（建议 30 分钟）**：
   - Prometheus/Grafana：`mall_orders_total` 增长、`mall_pay_success_rate ≥ 0.95`、`mall_cache_hit_ratio`（detail/list 等）> 0.8、`mall_ai_cost_today` 远离日限额 80%、`up == 1`、Hikari 活跃连接无持续打满、P95 正常；
   - 日志：`app.log` 无连续 ERROR；`biz-events.log` 中 `order_status`/`stock_change`/`ai_call`/`price_change` 事件完整；`cache_invalidation_event` 中 `FAILED/DEAD` 无堆积（定时重试应清除）；
   - 数据库：`mysql.slow_log` 无新增大量 >0.5s 慢 SQL；`SHOW PROCESSLIST` 无长时间阻塞。
4. **小程序灰度**：
   - 先上传体验版，内部成员真机验证 → 提交审核 → 审核通过后选择**分阶段发布**（如先 10% 用户 1~2 天 → 观察崩溃/支付/退款/客服反馈 → 30% → 50% → 100%）；
   - 后端保持向后兼容（API 字段只增不删），新旧小程序版本可同时在线；
   - 灰度期间关注微信后台「运维中心」错误日志、支付成功率、退款率与客服反馈。
5. **全量与收尾**：全量后保留上一版本镜像/小程序版本与最近 7 天备份；更新发布记录（版本号、镜像 digest、Flyway 版本、变更内容、回滚点）。

## 4. 回滚步骤

### 4.1 应用回滚（代码/镜像级，分钟级）

- **Docker 部署**：`docker compose` 重新部署上一版镜像（建议构建时打版本 tag 或保留 `docker image ls` 中上一版 image id，`docker tag` 回上一版后 `up -d --no-build api`），或回退代码到上一发布 tag 重新构建；`api` 有 `restart: unless-stopped` 与健康检查，回滚后确认 `/actuator/health` UP。
- **直接 jar 部署**：保留上一版 `mall-boot-*.jar`，替换后重启进程，检查健康与冒烟接口。
- **数据库**：Flyway 迁移仅追加、向前兼容（V12 只加表/索引），应用回滚**无需回滚数据库**；禁止删除已应用的 Flyway 记录或执行破坏性 `flyway undo`。若新版本写入了旧版本不兼容的数据，按业务评估保留或脚本修正。
- **Redis**：代码回滚后若缓存结构/序列化有变化，可 `redis-cli -a "$REDIS_PASSWORD" FLUSHDB`（仅缓存 `mall:cache:*` 与登录会话 `mall:sid:*`，会导致全员重新登录，慎用；优先仅删除 `mall:cache:ver:catalog` 与相关 key）。
- **配置回滚**：恢复上一版 `deploy/.env.prod` / Nginx 配置后重启对应容器；证书回滚保持旧证书文件。
- **验证**：回滚后再次执行冒烟清单（列表/详情/登录/下单/支付/管理端）+ 查看指标恢复。

### 4.2 小程序回滚

- **分阶段发布期间**：在微信公众平台「版本管理」暂停/终止分阶段发布，线上会保留全量前的线上版本；修复后重新提审。
- **已全量发布**：在「版本管理 → 线上版本」选择**版本回退**（微信支持回退至上一个线上版本，受平台次数限制）；若无历史版本或需紧急修复，重新提交上一稳定版本代码并走加急审核。
- **兼容性**：回滚小程序前确认后端接口向后兼容（通常后端先回滚或保持兼容，不建议小程序回滚到与当前后端不兼容的旧版本）。

### 4.3 数据级灾难恢复（备份恢复，最后手段）

- 备份策略：`backup` 容器每日执行 `backup.sh`（`mysqldump --single-transaction --no-tablespaces --triggers --hex-blob | gzip -9` 导出全库 + `tar -czf` 打包上传目录 + `sha256` 校验文件），默认保留 7 天；RPO ≤ 24h（每日一次），实际恢复耗时本地演练约 5 秒（见 `docs/backup-drill.md`）。
- 恢复步骤（隔离环境先验证再切生产）：
  ```bash
  # 校验备份完整性
  cd /backup && sha256sum -c backup-<STAMP>.sha256
  # 恢复到空库（隔离库演练）或停写后的生产库
  DB_HOST=mysql DB_PORT=3306 DB_USER=root DB_PASSWORD=<root> DB_NAME=secondhand_mall \
    BACKUP_FILE=/backup/db-<STAMP>.sql.gz \
    UPLOAD_ARCHIVE=/backup/uploads-<STAMP>.tar.gz UPLOAD_DIR=/app/uploads \
    bash deploy/restore.sh
  # 启动应用后清缓存并核对关键表行数、商品/订单/图片可访问
  ```
- 数据损失窗口：最近一次成功备份之后产生的订单/支付/库存变更需结合支付渠道对账与日志（`biz-events.log`）人工补录；恢复后必须暂停写入并通知业务方。

## 5. 发布检查清单（打印版）

- [ ] `mvn clean package` 全量单测通过（当前 86 项）；`admin-web` 构建通过；小程序对应环境构建通过
- [ ] `deploy/.env.prod` 已填真实密钥，无 `CHANGE_ME`，文件不入库
- [ ] `docker compose ... config -q` 通过；证书已放入 `deploy/nginx/certs/` 且在有效期内
- [ ] 预发/测试环境用 `--profile` 对应配置验证 ProdGuard、mock 拒绝、Swagger/Actuator 受限
- [ ] 上线前手工备份并校验 sha256；确认保留 7 天策略与磁盘余量
- [ ] 监控告警（Prometheus 抓取正常、规则加载、`alertmanager` 运行且 `deploy/alertmanager.yml` 已替换为真实通知网关并能收到测试告警）
- [ ] `deploy/secrets/apiclient_key.pem` 已就位（权限 600、目录 700），`WXPAY_*` 与回调域名已配置，真实支付/退款/登录联调通过
- [ ] 小程序类目/资质/隐私协议/合法域名/支付商户资质齐全
- [ ] 灰度比例与观察指标明确；回滚镜像/版本/备份点已记录
- [ ] 发布记录与验收文档更新
