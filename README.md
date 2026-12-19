# 拾光集 · 二手图书与服装交易平台

**Java 17 · Spring Boot 3.5 · MySQL 8.4 · Redis 7.4 · Maven · Flyway** · [MIT License](LICENSE)

同一本书的不同品相各有库存，一件二手外套却只能卖给一个人。拾光集在同一套结算流程里处理这两种库存模型，覆盖回收估价、质检入库、商品审核、下单支付和售后退款。

[两分钟演示视频](docs/media/shiguang-demo.mp4) · [交易时序与 ER 图](docs/trade-flow.md) · [测试和 SQL 实验](docs/verification.md) · [项目全览](docs/project-description.md)

| 按品相选购 | 确认商品和金额 | 退款完成 |
| --- | --- | --- |
| ![商品详情](docs/media/detail.png) | ![结算快照](docs/media/checkout.png) | ![退款结果](docs/media/refunded.png) |

以上是本地 H5 预览，使用虚构收货资料和模拟支付。[运营端订单列表](docs/media/orders.png)与[退款审核](docs/media/review.png)可查看同一笔订单。

## 三个可以复现的结果

| 场景 | 本地验证结果 | 代码 |
| --- | --- | --- |
| 50 行购物车 | 列表 SELECT 从 101 次降至 1 次，汇总从 51 次降至 1 次 | [CartSnapshot](backend/mall-trade/src/main/java/cn/shiguang/trade/CartSnapshot.java) |
| 8 个买家抢最后一本书 | 1 笔订单，1 件库存被预留，其余 7 人的购物车保留 | [CheckoutMySqlIT](backend/mall-boot/src/test/java/cn/shiguang/trade/CheckoutMySqlIT.java) |
| 订单取消后收到两次相同付款通知 | 订单保持取消，只登记一笔退款，库存只释放一次 | [TradeClosureTest](backend/mall-trade/src/test/java/cn/shiguang/trade/TradeClosureTest.java) |

查询数由 MySQL 会话计数器测量。并发测试使用本机 InnoDB，支付使用模拟渠道。具体环境、断言和限制见[验证记录](docs/checkout.md)。

## 先跑测试

在仓库根目录使用完整 JDK 17 和 Maven 3.9。常规测试使用 H2、进程内 HTTP 测试服务和临时证书，无需数据库服务、微信商户号或模型密钥。

```sh
mvn -B -ntp -f backend/pom.xml clean verify
```

本地通过 **142 项常规测试和 12 项 MySQL 集成测试**。上面的命令只运行常规测试。使用[专用库](docs/checkout.md)可重跑并发和故障注入场景。全量 JaCoCo 报告的交易模块行覆盖率为 **84.6%**，全项目为 **45.4%**。参阅[覆盖率与实验条件](docs/verification.md)和 [GitHub Actions 工作流](.github/workflows/backend.yml)。

## 跑一笔交易

需要 Docker Compose 和 Node.js 22 或更高版本。使用独立开发环境，默认映射到本机 8080、3306、6379。以下命令适用于 Bash。

```bash
# 如需登录运营端，启动前设置自选的 DEMO_ADMIN_PASSWORD，至少 16 位，仅用于本机演示。
docker compose -f deploy/docker-compose.yml --profile app up -d --build
# 首次启动需要下载依赖并完成数据库迁移。等待 health 返回 UP 再继续。
curl -fsS http://127.0.0.1:8080/actuator/health
docker compose -f deploy/docker-compose.yml exec -T mysql sh -c \
  'MYSQL_PWD="$MYSQL_PASSWORD" mysql -umall --default-character-set=utf8mb4 secondhand_mall' < dev/fixtures/demo.sql
node dev/demo-checkout.mjs
```

脚本会以本地模拟会员登录，检查购物车为空，加入《山谷来信》，并发提交 8 次相同订单，然后取消。预期只生成一个订单，最终状态为 `CANCELLED / CLOSED`。脚本会写入演示会员地址、订单与库存事件，默认归还库存。可选参数和 PowerShell 说明见[演示手册](docs/checkout.md)。

- 接口文档位于 [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html)，指标位于 [Prometheus 端点](http://127.0.0.1:8080/actuator/prometheus)。
- 停止服务可用 `docker compose -f deploy/docker-compose.yml --profile app down`，保留数据卷。
- 也可[使用已有的独立 MySQL 和 Redis](docs/development-log.md#使用已有存储)。运营端和小程序分别在 [admin-web](admin-web) 与 [miniapp](miniapp)。

### 在浏览器打开两个客户端

在两个终端从项目根目录运行。开发服务器默认代理到本机 8080 端口，可用 `MALL_BACKEND` 指向本机其他端口。H5 的本地登录和上面的脚本共用演示会员，运行脚本前先确认购物车为空。

```sh
npm --prefix miniapp ci
npm --prefix miniapp run dev:h5 -- --port 15180
```

```sh
npm --prefix admin-web ci
npm --prefix admin-web run dev -- --host 127.0.0.1 --port 15179 --strictPort
```

在[会员端](http://127.0.0.1:15180/)打开「我的」并选择「本地体验登录」。在[运营端](http://127.0.0.1:15179/)用 `local-admin` 和启动前设置的演示密码登录。H5 仅用于浏览器预览，微信专属功能需要使用开发者工具或真机。

## 后端设计

一个 Spring Boot 进程，七个 Maven 模块。库存与交易记录在同一个 MySQL 事务内提交，缓存失效和退款确认有各自的重试路径。

```mermaid
flowchart LR
    client[小程序 / 运营端] --> api[mall-boot]
    api --> auth[mall-auth · 身份与权限]
    api --> catalog[mall-product · 商品查询]
    api --> trade[mall-trade · 购物车与交易]
    api --> recycle[mall-recycle · 回收与结算]
    api --> ai[mall-ai · 内容审核与定价]
    auth --> redis[(Redis)]
    catalog --> redis
    trade --> db[(MySQL)]
    trade --> wx[微信支付 / 本地模拟]
    trade -->|同事务写缓存事件| db
    catalog -. 提交后清理及补偿 .-> redis
    recycle --> db
    ai --> db
    catalog --> db
```

`mall-common` 提供身份对象、业务异常、事件、指标与[数据库租约锁](backend/mall-common/src/main/java/cn/shiguang/common/JdbcJobLock.java)。

| 设计问题 | 实现与权衡 |
| --- | --- |
| 同一购物车被重复提交怎么办？ | [OrderService](backend/mall-trade/src/main/java/cn/shiguang/trade/OrderService.java) 先锁勾选行，再查会员请求键。数据库唯一约束兜底，订单行使用与计价相同的快照。 |
| 支付回调丢失或迟到怎么办？ | [PayService](backend/mall-trade/src/main/java/cn/shiguang/trade/PayService.java) 复用查单和回调的入账逻辑。取消前确认渠道状态，已取消订单到账则由[退款任务](backend/mall-trade/src/main/java/cn/shiguang/trade/RefundCompensationJob.java)处理。 |
| Redis 故障能否影响库存判断？ | 库存条件更新以 MySQL 为准。[缓存失效事件](backend/mall-product/src/main/java/cn/shiguang/product/CacheInvalidator.java)与业务同事务写入，提交后清缓存，回执丢失可补投。 |
| 模型能否直接发布商品或修改价格？ | [审核服务](backend/mall-ai/src/main/java/cn/shiguang/ai/ContentReviewService.java)隔离待审内容。[定价引擎](backend/mall-ai/src/main/java/cn/shiguang/ai/PricingEngine.java)保留规则和统计依据，异常标记用于复核。 |
| 普通退款调用超时怎么办？ | [RefundService](backend/mall-trade/src/main/java/cn/shiguang/trade/RefundService.java) 先持久化原单号，事务外调用渠道。回调和查单按在途状态更新。未发货退款按[原出库批次](backend/mall-ai/src/main/java/cn/shiguang/ai/StockCostLedger.java)恢复成本。 |

## 进一步阅读

[架构设计](docs/architecture.md) · [数据库设计](docs/database-design.md) · [定价演示](docs/pricing-demo.md) · [微信支付](docs/wxpay-v3.md) · [发布检查](docs/release-checklist.md)

## 使用边界

- 本地模拟登录与支付仅供隔离演示。正式环境需要自有 AppID、HTTPS 域名、支付证书和回调配置。真实微信支付、退款、云模型与小程序真机尚未完成本轮联调。
- [历史压测报告](docs/benchmark.md)有独立的机器、数据集和负载条件。查询次数、并发正确性和生产吞吐量是不同指标。
- [开发记录](docs/development-log.md)保留各阶段设计和演示步骤。[部署目录](deploy)包含生产配置示例、监控和备份脚本。

## 许可

本项目的原创代码采用 [MIT 许可证](LICENSE)。第三方依赖及素材遵循各自的许可条款。
