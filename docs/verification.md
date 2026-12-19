# 交易测试、SQL 实验与异常排查

[项目首页](../README.md) · [复现步骤](checkout.md) · [时序图和数据模型](trade-flow.md) · [集成测试](../backend/mall-boot/src/test/java/cn/shiguang/trade/CheckoutMySqlIT.java)

## 测试和覆盖率

本地 Windows、JDK 17、Maven 3.9.4、MySQL 8.4.9，真实 InnoDB 事务。常规测试 142 项，MySQL 集成测试 12 项，合计 154 项，无失败、错误或跳过。Redis 故障、支付超时和回调时序用可控测试替身注入。另用本机 Redis 7.4.11 和模拟支付执行 HTTP 演示。

先按[专用测试库说明](checkout.md)设置 `MALL_IT_PASSWORD`。以下命令与 [CI](../.github/workflows/backend.yml) 使用同一组选项，包含 MySQL 测试并聚合七个模块。未设置环境变量时，请使用首页的常规测试命令。

```sh
mvn -B -ntp -f backend/pom.xml -Pcoverage clean verify '-Dtest=*Test,CheckoutMySqlIT' -Dsurefire.failIfNoSpecifiedTests=false
```

打开 `backend/mall-boot/target/site/jacoco-aggregate/index.html`，或解析同目录的 `jacoco.xml`。工作流将测试 XML 和汇总报告作为 `backend-test-reports` 保存。单独运行常规测试时结果会不同。

| 统计范围 | 覆盖行 / 总行 | 行覆盖率 | 分支覆盖率 |
| --- | ---: | ---: | ---: |
| 全项目 | 4315 / 9513 | 45.4% | 35.6% |
| mall-trade | 1314 / 1553 | 84.6% | 62.9% |
| mall-product | 413 / 866 | 47.7% | 35.8% |
| mall-recycle | 568 / 914 | 62.1% | 55.8% |
| mall-ai | 1772 / 5478 | 32.3% | 26.6% |
| mall-auth | 26 / 164 | 15.9% | 12.5% |
| mall-common | 160 / 435 | 36.8% | 16.0% |
| mall-boot | 62 / 103 | 60.2% | 77.9% |

统计以 JaCoCo XML 根节点和各模块 `LINE`、`BRANCH` 计数为准。认证和 AI 模块仍有较多未覆盖分支。自动测试覆盖不到真实商户、真机、模型供应商和多机故障。

## 50 行购物车对照

使用 [CheckoutReadProbe](../backend/mall-boot/src/test/java/cn/shiguang/trade/CheckoutReadProbe.java) 重放旧版图书列表的查询模式。设置 `MALL_IT_PLAN=true` 后重新执行上方命令，在日志里查找 `CART_PLAN` 和 `CART_TIME`。PowerShell 用 `$env:MALL_IT_PLAN='true'`，Bash 用 `export MALL_IT_PLAN=true`。

同一连接、同一事务、50 行图书，每种方案预热 5 次，再交替执行各 30 次。用 `System.nanoTime()` 记录 JDBC 调用区间，取中间两个样本均值和第 29 个有序样本。运行期间启用 JaCoCo。基线只执行旧查询和结果映射，新方案还组装列表 DTO。以下是一次本机采样，网络、数据量、执行顺序和 JVM 状态都会影响结果。

| 方案 | SELECT 次数 | 中位数 | P95 |
| --- | ---: | ---: | ---: |
| 旧查询模式，逐行查价和库存 | 101 | 12.019 ms | 14.906 ms |
| 当前列表，单次联表 | 1 | 0.749 ms | 1.343 ms |

新查询的 `EXPLAIN ANALYZE` 关键节点如下，隐藏了随机测试会员 ID。

```text
Nested loop left join                             rows=50 loops=1
  Nested loop left join                           rows=50 loops=1
    Nested loop inner join                        rows=50 loops=1
      Sort: c.id DESC                             rows=50 loops=1
        Index lookup on cart_item using member_id rows=50 loops=1
      Single-row index lookup on product PRIMARY  rows=1  loops=50
    Single-row index lookup on book_sku PRIMARY   rows=1  loops=50
  Single-row index lookup on clothing_item product_id rows=0 loops=50
```

数据库内部仍有逐行索引访问。节省的是应用与数据库之间的往返。本次采样对服装表使用商品 ID 索引。此前仅有两行服装数据时也观察到全表扫描加哈希连接。扩容时应使用真实分布复查这一节点及排序开销。CI 固定断言读取次数，不以耗时作为通过条件。此实验不包含 HTTP 或压测流量。

## 出现异常时看哪里

[指标实现](../backend/mall-common/src/main/java/cn/shiguang/common/BizMetrics.java) · [告警规则](../deploy/alert-rules.yml) · [缓存投递](../backend/mall-product/src/main/java/cn/shiguang/product/CacheInvalidator.java)

| Prometheus 计数器 | 含义 | 排查路径 |
| --- | --- | --- |
| `mall_late_payments_total` | 已取消订单首次登记迟到付款退款 | 查订单状态与 SYSTEM 退款，确认库存仅释放一次 |
| `mall_refund_uncertain_total` | 退款调用异常或收到 ABNORMAL 的次数 | 以原退款单号核对渠道，查看 next_check。多次查询可重复计数 |
| `mall_refund_closed_total` | 渠道关闭推动本地退款转为 FAILED | 核对资金去向后决定是否重发 |
| `mall_cache_outbox_dead_total` | 失效事件达到五次失败 | 确认 Redis 已恢复，核查事件 ID 和 last_error 后再处理 |

这些进程计数器反映增量，重启会重置。排查历史积压要查数据库。

```sql
SELECT order_id, refund_no, status, initiator, next_check
FROM refund_record
WHERE status IN ('REQUESTED','PROCESSING') AND (next_check IS NULL OR next_check <= NOW(3))
ORDER BY next_check, order_id LIMIT 20;

SELECT id, product_id, status, attempts, last_error, next_retry_at
FROM cache_invalidation_event
WHERE status IN ('PENDING','FAILED','DEAD')
ORDER BY id LIMIT 50;
```

商品变化事件在业务事务中写为 `PENDING`。提交后执行 Redis pipeline，独立线程写回结果。进程在提交后崩溃或回执队列满时，定时扫描仍能读到事件。失败按尝试次数乘 10 秒退避，五次失败后转 `DEAD`。核查原因并恢复 Redis 后，可在运维变更流程中按单个 ID 且仅限 `DEAD` 状态重置为 `PENDING`、尝试次数归零、清空重试时间。重复投递可能多次递增目录版本，代价是旧缓存提前失效。该机制只服务商品缓存，不负责资金变动或保证订阅消息送达。
