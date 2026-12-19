# 交易验证手册

[返回首页](../README.md) · [MySQL 测试源码](../backend/mall-boot/src/test/java/cn/shiguang/trade/CheckoutMySqlIT.java) · [支付与退款回归测试](../backend/mall-trade/src/test/java/cn/shiguang/trade/TradeClosureTest.java)

## 从空库跑并发测试

环境为完整 JDK 17、Maven 3.9、MySQL 8.4。命令从仓库根目录执行。测试在真实 Spring 事务代理下调用交易服务，使用 HikariCP 和 Flyway，不启动 Web 服务、Redis 或定时调度。测试只接受本机端口和专用密码，固定访问 `mall_it@127.0.0.1/mall_checkout_it`。它会写测试数据，不清空任何表。

以下 Bash 示例创建一次性容器。等待 MySQL 就绪后执行 Maven，测试结束后停止该容器。已配置本机专用数据库的读者可直接执行 Maven 命令。

```bash
export MALL_IT_PASSWORD=local_ci_only
docker run -d --rm --name shiguang-checkout-it -p 127.0.0.1:23386:3306 \
  -e MYSQL_DATABASE=mall_checkout_it -e MYSQL_USER=mall_it \
  -e MYSQL_PASSWORD="$MALL_IT_PASSWORD" -e MYSQL_RANDOM_ROOT_PASSWORD=yes mysql:8.4

docker exec shiguang-checkout-it mysql -h127.0.0.1 -umall_it -p"$MALL_IT_PASSWORD" mall_checkout_it -e "SELECT 1"
# 上一条能返回 1 后继续
mvn -B -ntp -f backend/pom.xml -pl mall-boot -am test \
  -Dtest=CheckoutMySqlIT -Dsurefire.failIfNoSpecifiedTests=false
docker stop shiguang-checkout-it
```

PowerShell 7 中对已启动的测试库执行以下命令。若修改映射端口，同步设置 `MALL_IT_PORT`。

```powershell
$env:MALL_IT_PASSWORD = 'local_ci_only'
$env:MALL_IT_PORT = '23386'
mvn.cmd -B -ntp -f backend/pom.xml -pl mall-boot -am test "-Dtest=CheckoutMySqlIT" "-Dsurefire.failIfNoSpecifiedTests=false"
```
预期在 **mall-boot** 模块看到 `Tests run: 12, Failures: 0, Errors: 0, Skipped: 0`。上游模块没有同名用例，因此允许它们跳过匹配。CI 同时选中 `*Test,CheckoutMySqlIT`，额外检查集成测试与 JaCoCo 报告存在，见[汇总验证命令](verification.md)。
预期在 **mall-boot** 模块看到 `Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`。上游模块没有同名用例，因此允许它们跳过匹配。工作流额外检查测试报告存在，避免测试类改名后意外跳过。

## 结果与证据

本轮本地环境为 Windows、JDK 17、MySQL 8.4.9 InnoDB、`REPEATABLE-READ`。空库执行了 20 个 Flyway 脚本，最新版本 V21。并发用例使用 `CyclicBarrier` 统一放行多线程，每次操作进入独立事务。它们验证数据约束，不衡量吞吐量。

| 用例 | 构造 | 断言 |
| --- | --- | --- |
| 购物车读放大 | 1 行与 50 行图书，各行 SKU 价 10 元、商品价 29 元 | 列表和汇总各 1 次 SELECT，50 行按 SKU 价合计 500 元 |
| 原请求重试 | 8 个请求，同会员、同键、数量 2 | 一个订单号，一条预留事件，锁定 2 本。重新加购不同数量再用旧键会冲突 |
| 同购物车不同键 | 8 个请求，库存充足 | 只有一笔成功，库存只减 1 |
| 多会员抢购 | 8 人购买库存为 1 的同一 SKU | 1 人成功，7 人保留购物车，可售 0，锁定 1 |
| 单件服装 | 2 人抢同一件外套 | 一个买家获得锁定，另一人看到售罄。取消后恢复可售 |
| 支付通知重投 | 同一交易号并发通知 8 次 | 返回已支付，只产生一条消耗事件，预留量归零 |
| 确认内容重放 | 同一份确认信息并发提交 8 次，包含售罄项 | 一张订单，售罄项保留。相同地址和确认值可重放，换地址 ID 拒绝 |
| 单价互换 | 两种商品单价分别加减 1 元 | 总额未变也拒绝旧确认值，不生成订单 |
| 同单并发退款 | 2 件图书来自两个批次，8 次管理员审批 | 一个退款号，一条 RETURN 事件，两个批次分别恢复 |
| 成本批次损坏 | 第二批次退回量将超过原始入库量 | 成本修正回滚到保存点，退款与实物库存正常提交 |
| 订单回滚 | 在业务事务中验证 PENDING 后回滚 | 订单、事件与提交后统计均不生效 |
| 缓存故障 | 首次失效抛异常，之后恢复并扫描 | 事件从 FAILED 变为 DONE，共尝试 2 次 |

### 购物车 SQL 对照

在同一台 MySQL 上对优化前后两份代码运行相同的 1 行、50 行样本。在一个 Spring 事务内固定物理连接，用 `SHOW SESSION STATUS LIKE 'Com_select'` 对每个方法做前后差分。准备数据和断言自身的查询不计入测量区间。

| 购物车行数 | 旧列表 | 新列表 | 旧汇总 | 新汇总 |
| ---: | ---: | ---: | ---: | ---: |
| 1 | 3 | 1 | 2 | 1 |
| 50 | 101 | 1 | 51 | 1 |

旧实现加载列表后逐行读取价格、库存，汇总再逐行读取价格。新实现由 [CartSnapshot](../backend/mall-trade/src/main/java/cn/shiguang/trade/CartSnapshot.java) 按商品类型关联 SKU 和服装明细，利用 `book_sku(product_id,sku_id)` 与 `clothing_item(product_id)` 的唯一性避免行数膨胀。列表、汇总仍是两个独立 API。表中数字仅代表 SELECT 次数，不能等比例换算成延迟改善。当前仓库中的回归断言只对新实现生效。

### 一次下单的事务边界

1. 确认页调用 `GET /api/cart/checkout`，一次查询返回可结算清单、汇总与 `checkoutToken`。下单接口 `POST /api/order` 接收 `requestKey`、`addressId` 和 `checkoutToken`。同一意图重试时原样复用三项。
2. 先锁勾选行，再查 `(member_id, request_key)`。已存在的请求比对确认值和地址 ID，匹配即返回原订单。新请求校验地址归属、重读可结算商品并比较逐行价格和数量。若变化，返回 409 并提示刷新。未带确认值的旧客户端维持全量勾选校验，遇售罄整单拒绝。
3. 图书以条件 UPDATE 检查价格和可售数量。服装先锁实物，再核对当前售价。下单还会检查商品仍然上架，整单成功后只移除已购项。订单编号使用 UUID 和数据库唯一约束。
4. 商品缓存失效记录和业务数据同事务提交。Redis 调用在提交后执行。退款只在预留记录首次从 `CONSUMED` 转为 `RELEASED` 时恢复实物并按原始出库明细还原成本批次。详见[交易时序](trade-flow.md)。

## HTTP 演示

在独立开发环境启用 `local`、`WX_MOCK=true`、`WXPAY_MOCK=true`、`AI_MOCK=true`，连接 MySQL 与 Redis。使用 [README](../README.md) 中的 Compose 启动方式时，PowerShell 7 可按如下方式装入数据。

```powershell
Invoke-RestMethod http://127.0.0.1:8080/actuator/health
Get-Content -Raw -Encoding UTF8 dev/fixtures/demo.sql | docker compose -f deploy/docker-compose.yml exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -umall --default-character-set=utf8mb4 secondhand_mall'
node dev/demo-checkout.mjs
```

[演示脚本](../dev/demo-checkout.mjs) 只连接 127.0.0.1，默认端口 8080，可用 `API_HOST_PORT` 覆盖。每轮使用新请求键，复用演示会员地址。请勿连接真实交易环境。演示账号已有购物车内容时脚本主动退出。

| 命令 | 订单 | 支付单 | 库存与退款 |
| --- | --- | --- | --- |
| `node dev/demo-checkout.mjs` | CANCELLED | CLOSED | 预留释放，可重复演示 |
| `node dev/demo-checkout.mjs --late` | CANCELLED | SUCCESS | 取消后重复通知，生成一张 SYSTEM 退款单，每分钟扫描处理 |
| `node dev/demo-checkout.mjs --pay` | PAID | SUCCESS | 重复通知只消耗一件库存。该模式会消耗演示库存，建议最后运行 |

查询迟到付款的处理进度，按脚本打印的订单 ID 核对。

```sql
SELECT o.id, o.status AS order_status, p.status AS pay_status,
       r.refund_no, r.status AS refund_status, r.next_check
FROM order_master o
JOIN pay_record p ON p.order_id=o.id
LEFT JOIN refund_record r ON r.order_id=o.id
WHERE r.initiator='SYSTEM'
ORDER BY o.id DESC LIMIT 10;
```

使用发布候选包的 JAR、本机 MySQL 8.4.9、Redis 7.4.11 和模拟渠道验证取消、取消后迟到付款、成功支付及普通退款。每轮脚本发起 8 次并发下单。演示库的成本批次按售价的 40% 构造，用于验证数据流转，不代表真实成本。未在 GitHub 托管运行器或 Docker 引擎上执行。

## 失败时如何处理

- 关单前查到已支付，先补记支付与消耗库存，再向调用方拒绝取消。关单是否成功无法确认时先保留库存，后续重查。
- 已取消订单到账时，在同一事务写入支付成功及退款任务。退款请求超时后先查询原单，确认不存在才复用原商户退款单号。明确异常转人工核查。参见[退款流程与历史数据核对](wxpay-v3.md)。
- 普通退款、补偿查单和未过期支付单的主动查询已移到数据库事务外。微信预支付、取消前查单关单、余额切换前关单仍可能延长持锁时间。尚未覆盖真实微信网络、跨机故障和持续高负载。
