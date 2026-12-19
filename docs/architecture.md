# 拾光集架构

```mermaid
flowchart TD
  mini[微信小程序] --> boot[mall-boot / HTTP]
  web[运营管理端] --> boot
  boot --> auth[mall-auth 认证与会员]
  boot --> product[mall-product 商品与库存]
  boot --> trade[mall-trade 购物车与订单支付]
  boot --> recycle[mall-recycle 回收与旧系统适配]
  boot --> ai[mall-ai 识别审核与定价]
  boot --> common[mall-common 响应与异常映射]
  boot --> mysql[(MySQL 业务数据与迁移)]
  boot --> redis[(Redis 缓存)]
```

`mall-boot` 聚合其余六个模块。`mall-auth` 负责会员、会话和运营端权限。匿名商品查询通过公开路径放行，会员与运营接口显式声明权限。业务接口统一返回 code、message、data，Actuator、OpenAPI 与外部回调各自遵循协议。

```mermaid
flowchart LR
  cart[购物车] --> product[product]
  order[订单行快照] --> product
  product -->|BOOK| book[book_product]
  book --> master[ISBN 主数据]
  book --> sku[book_sku 品相与可售数量]
  product -->|CLOTHING| item[clothing_item 唯一实物状态]
  order --> reserve[订单行预留]
  reserve -.-> sku
  reserve -.-> item
```

交易模块在同一 MySQL 事务中写入订单、预留记录和库存事件。图书按 SKU 条件扣减，服装按单件锁定。Redis 缓存商品读模型，交易仍以数据库条件更新结果为准。回收提供入库来源与成本，AI 生成候选信息，运营审核后才能发布。并发和失败场景见[交易验证](checkout.md)。


## 阶段十一：性能、可观测性与部署拓扑

```mermaid
flowchart LR
  subgraph 读路径
    c1[商品列表/搜索] --> cs["CacheService<br/>mall:cache 前缀"]
    c2[商品详情] --> cs
    c3[首页/热销榜] --> cs
    c4[分类树] --> cs
    cs -->|命中| r[返回展示数据]
    cs -->|未命中| db[(MySQL)]
  end
  subgraph 写路径
    o[下单/支付/退货/发布/调价] --> tx[数据库事务]
    tx --> ev[ProductChangedEvent]
    ev --> log[(cache_invalidation_event)]
    log -->|提交后| ci[CacheInvalidator]
    ci -->|Redis pipeline| cs
    ci -.异步写回结果与失败重试.-> log
  end
  subgraph 可观测性
    api[mall-boot] -->|X-Trace-Id / MDC| app[logs/app.log 按天滚动]
    api --> biz[logs/biz-events.log<br/>ai_call/order_status/stock_change/price_change]
    api --> prom["/actuator/prometheus<br/>Micrometer"]
  end
```

- **缓存清单**（`CacheService` 统一封装，key 前缀 `mall:cache:`，JSON 序列化，TTL 附加 0~10% 随机抖动防雪崩，空值哨兵 `__NULL__` 60s 防穿透，命中/未命中埋点 `mall_cache_hit_ratio` / `mall_cache_requests_total`）：

| 命名空间 | key 示例 | TTL | 失效方式 |
|---|---|---|---|
| `categories` | `categories` | 10min | 分类变更时删除（管理端分类维护） |
| `detail` | `detail:{productId}` | 5min（热点自动延长至 30min） | 商品变更事件删除对应 key；热点按详情访问滑动窗口 QPS ≥ 阈值（默认 10）判定 |
| `home` | `home` | 5min | 商品/库存变更事件删除 |
| `hot` | `hot` | 30min | 商品/库存变更事件删除 |
| `list` / `search` | `list:v{catalogVersion}:{kw}:{categoryId}:{page}:{size}` / `search:v{ver}:...` | 2min | 版本号 `mall:cache:ver:catalog` 递增整体失效（无需 SCAN） |

- **一致性边界**　展示数据允许短暂过期。下单、支付和退款以 MySQL 中的商品、订单和库存为准。商品变动与 `PENDING` 事件同事务写入，提交后执行缓存失效操作，异步保存投递结果。每 10 秒扫描待处理事件，第五次失败转为 `DEAD`。详见[时序图](trade-flow.md)和[故障排查](verification.md)。
- **可观测性**：`TraceIdFilter`（最高优先级）读取上游合法 `X-Trace-Id` 或生成 16 位 hex 写入 MDC 并通过响应头回传；Logback 按天滚动（app 14 天 / biz-events 30 天），`AsyncAppender` 异步入盘；`BizLogger` 输出四类结构化 JSON 事件（`ai_call`、`order_status`、`stock_change`、`price_change`）；Micrometer + Actuator `/actuator/prometheus` 暴露 `mall_orders_total`、`mall_pay_success_rate`、`mall_ai_cost_today`、`mall_ai_daily_limit`、`mall_ai_budget_usage_ratio`、`mall_cache_hit_ratio`、`mall_cache_requests_total` 等。
- **部署拓扑**：`deploy/docker-compose.prod.yml`（MySQL 8.4 数据卷 + 慢查询表 + 每日备份容器 / Redis 7.4 密码 + AOF / 后端多阶段分层镜像 + 健康检查 + `unless-stopped` / Nginx TLS 终止 + gzip + 静态资源 + `/uploads` + `/api` 反代并屏蔽 Actuator/Swagger / 可选 `monitor` profile：Prometheus + Grafana）。生产 profile 由 `ProdGuard` 在启动早期强制校验配置（拒绝 mock、演示口令、默认密钥、开启的 API 文档与过度暴露的端点）。

## 演进路线

> 约束：当前阶段**不引入**分库分表、微服务、消息队列等分布式组件；以下为业务量增长后的演进方向，按优先级排列，供后续阶段评估，不代表已实现。

1. **数据库扩展**　对管理端报表和导出可评估只读副本。按实际数据分布验证订单游标分页及 AI 日志统计的执行计划，再决定是否归档或分片。当前测试没有验证千万级单表。
2. **缓存与热点保护**：热点商品详情本地缓存（Caffeine 多级缓存）降低 Redis 往返；库存热点行（秒杀式同 SKU 高并发下单）可演进为 Redis 预扣 + 消息队列异步落单 + 对账补偿；当前压测下单瓶颈在数据库热点行锁（见 `docs/benchmark.md`）。
3. **多实例任务**　退款补偿、超时关单和缓存重试已使用数据库租约配合条件更新。跨服务拆分时可继续使用事件表，并根据延迟和积压量评估是否增加消息队列。
4. **分布式会话与网关**：会话已在 Redis（`mall:sid:{jti}`）天然支持多实例；后续接入 API 网关统一鉴权、限流、灰度路由；`/actuator/prometheus` 保持管理端口内网隔离，生产多实例由 Prometheus 服务发现抓取。
5. **可观测性完善**：接入 OpenTelemetry 链路追踪（traceId 与 span 关联，跨服务/跨异步线程透传）；接入真实 Alertmanager + 企业微信/钉钉通知通道；日志集中采集（ELK/Loki）；慢查询与 SQL 指标联动告警。
6. **存储与媒体**：上传图片由本地卷演进为对象存储 + CDN（版本化、生命周期策略、跨区域复制）；备份异地化并开启 binlog 增量恢复（降低 RPO）。
7. **真实渠道与外部系统**：微信支付 V3 全流程（JSAPI 下单、签名、回调验签、平台证书轮换、退款/对账）、真实微信登录正式联调、真实 LLM/OCR 供应商与国内合规数据链路、旧回收系统与外部书库正式对账与故障恢复演练；生产定时任务从单实例互斥演进为分布式调度。
8. **工程化**：CI/CD 流水线（单测、镜像扫描、SBOM、按版本 tag 发布）、蓝绿/金丝雀发布自动化、压测常态化（独立压测机 + JMeter/wrk 集群）。
