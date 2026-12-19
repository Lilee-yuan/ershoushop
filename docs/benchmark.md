# 整体压测报告（阶段十一）

> 历史版本的独立压测。当前代码已将缓存事件调整为事务内持久化，旧版写入吞吐量不适用于当前实现。新版查询实验见[测试与 SQL 对照](verification.md)。

> 工具说明：本机未安装 JMeter / wrk / hey / ab / k6，因此使用零依赖的 Node.js（v22）压测脚本 `dev/bench.mjs` 自实现等价语义——固定并发 worker、HTTP keep-alive 连接复用、持续压测指定时长，逐请求记录耗时并统计 QPS / P50 / P95 / P99 / 最大延迟 / 错误率（错误含网络错误、非 2xx、响应 `code != 0`，并保留错误样本）。所有原始结果 JSON 保存在 `.local/bench/`。

## 1. 压测环境

| 项 | 配置 |
|---|---|
| 机器 | 单台 Windows 开发机（客户端 Node 压测进程、Java 后端、MySQL、Redis 同机运行，互相竞争 CPU/磁盘） |
| 后端 | `mall-boot-1.0-SNAPSHOT.jar`（Java 17.0.12，Spring Boot 3.5.16，profile=local，WX_MOCK/AI_MOCK=true，端口 18081） |
| 数据库 | MySQL 8.4.9 本机 13306（`secondhand_mall`）；压测后 `order_master` 62,808 行（改造前基准阶段约 24,000 行，随压测下单持续增长） |
| 缓存 | Redis 7.4.11 本机 16379 |
| 压测客户端 | `node dev/bench.mjs`，单进程，`http.Agent({keepAlive:true})`，连接池大小 = 并发数 + 10 |
| 压测时长 | 每档 10s（建连/预热后开始计时；核心指标为 10s 平均值）；深分页对比 8s |
| 预热 | 正式采集前先以低并发短时运行，避免 JIT/连接池冷启动抖动；订单压测前额外 warmup 3s |

### 基准数据（`dev/perf-seed.sql`，可重复执行）

- 2,000 本压测图书 `BENCH-P11-B0001..B2000`（每本 1 个 GOOD SKU，库存 5，标题含搜索关键词）；
- 下单专用商品 `BENCH-P11-ORDER`（SKU 2118，初始库存 2,000,000，售价 10.00）；
- 100 个压测会员 `bench-1..100`（含收货地址），由 `dev/perf-prep.py` 自签 JWT 并写入 Redis 会话；
- `bench-history` 会员（id=147）含 20,000 笔历史订单（`BENCHO000001..020000`，id 71~20070，每 4 笔 1 笔 CANCELLED）用于深分页压测；
- 商品 51 含 5,000 条调价历史、`ai_call_log` 含 2,000 条压测事件。

## 2. 压测接口与负载模型

| target | 请求 | 说明 |
|---|---|---|
| `list` | `GET /api/product/list?page=1&size=20` | 商品列表（走缓存，首页聚合/列表统一缓存体系） |
| `search` | `GET /api/product/search?keyword=算法导论&page=1&size=20` | 商品搜索（全文索引 + 缓存） |
| `detail` | `GET /api/product/51` | 商品详情（热点 key `detail:51`，走缓存，TTL 5min + 抖动） |
| `order` | 每 worker 独立会员：`POST /api/cart {productId:2098,skuId:2118,quantity:1}` 后 `POST /api/order {requestKey:"bench-<run>-<worker>-<seq>",addressId}` | 下单全链路（购物车 + 事务下单 + 库存预留 + 冻结价格 + 发布库存变更事件），**仅统计 `/api/order` 延迟**；每轮迭代唯一 `requestKey` 保证幂等键不冲突 |
| `orders` | 会员 147：`GET /api/order?page=501&size=20`（偏移）vs `GET /api/order?page=1&size=20&cursor=10071`（游标） | 会员订单列表深分页（OFFSET 10000）对比 |
| `admin-orders` | 管理员：`GET /api/admin/order?page=501&size=20`（延迟关联偏移）vs `GET /api/admin/order?page=1&size=20&cursor=57503`（游标） | 管理端订单列表深分页（OFFSET 10000）对比 |

## 3. 改造前后核心接口对比（并发 50 / 100 两档）

改造前基线在阶段十代码上采集（`.local/bench/before-*.json`），改造后为阶段十一最终构建（`.local/bench/after-*.json`）。所有档位错误率均为 **0%**。

### 3.1 商品列表 `GET /api/product/list`

| 档位 | 版本 | QPS | P50 | P95 | P99 | 错误率 |
|---|---|---|---|---|---|---|
| 50 并发 | 改造前 | 3,334.7 | 14.33ms | 28.59ms | 40.26ms | 0% |
| 50 并发 | 改造后 | **7,502.0（+125%）** | 5.52ms | **14.18ms（-50%）** | 23.60ms | 0% |
| 100 并发 | 改造前 | 3,624.7 | 25.45ms | 65.31ms | 95.84ms | 0% |
| 100 并发 | 改造后 | **8,828.8（+144%）** | 10.05ms | **18.40ms（-72%）** | 35.82ms | 0% |

**分析**：列表接口改造前每次请求都要回源做覆盖索引查询 + 关联计算可售状态并序列化；统一接入 `CacheService`（key 含 catalog 版本号、TTL 2min + 10% 抖动）后命中走 Redis + JSON 反序列化，QPS 提升 1.25~1.44 倍，100 并发 P95 从 65ms 降到 18ms；同时版本号机制保证发布/调价/库存变更后整体即时失效。

### 3.2 商品详情 `GET /api/product/{id}`

| 档位 | 版本 | QPS | P50 | P95 | P99 | 错误率 |
|---|---|---|---|---|---|---|
| 50 并发 | 改造前 | 12,373.7 | 3.52ms | 7.55ms | 12.58ms | 0% |
| 50 并发 | 改造后 | 10,315.8 | 3.74ms | 10.05ms | 16.40ms | 0% |
| 100 并发 | 改造前 | 12,019.9 | 7.43ms | 13.18ms | 23.88ms | 0% |
| 100 并发 | 改造后 | **12,288.0（+2%）** | 7.29ms | **13.47ms** | 23.79ms | 0% |

**分析**：商品详情在阶段十已有简单缓存，本次改造并非“从无缓存到有缓存”，而是统一进 `CacheService`（空值缓存 60s 防穿透、TTL 抖动防雪崩、热点探测自动延长 TTL、命中率指标）。QPS 维持 1.0~1.2 万量级（基本持平，100 并发略优于基线），已受单台机器上 Node 客户端 + Java + 同机进程的 CPU 与 loopback 吞吐上限约束。改造过程中发现热点探测 `HotWindow` 初版使用 `synchronized` 导致 100 并发下详情 QPS 从 12.3k 降到 10.0k，改为 `AtomicLongArray` 分桶后恢复并超过基线（12,288）。详情第二次请求命中缓存已由 `/api/admin/ops/cache-stats` 验证：压测后 `detail` 命名空间 `hits=234,374, misses=1, hitRate=1.0`。

### 3.3 下单 `POST /api/order`（含加购前置步骤）

| 档位 | 版本 | QPS | P50 | P95 | P99 | 错误率 |
|---|---|---|---|---|---|---|
| 50 并发 | 改造前 | 407.3 | 69.71ms | 87.99ms | 103.37ms | 0% |
| 50 并发 | 改造后 | 354.9（-13%） | 78.65ms | 107.72ms（+22%） | 128.66ms | 0% |
| 100 并发 | 改造前 | 405.7 | 130.24ms | 168.75ms | 196.97ms | 0% |
| 100 并发 | 改造后 | 367.7（-9%） | 142.30ms | 189.74ms（+12%） | 227.75ms | 0% |

**诚实结论**：下单是本次唯一没有变快、反而略降的接口（QPS -9%~-13%，P95 +12%~+22%）。原因经逐项排查：

1. 下单写路径新增了阶段十一要求的可观测性与失效链路（**同步在事务提交后**）：
   - `ProductChangedEvent` → `CacheInvalidator` 在 `AFTER_COMMIT` 执行 1 次 Redis pipeline（DEL home/hot/detail + INCR catalog 版本）；
   - 每条订单写 2 条结构化 JSON 业务事件（`stock_change`、`order_status`）到 `biz-events.log`，1 条 `订单创建成功` 应用日志 + Micrometer `mall_orders_total` 计数；
   - 失效审计事件批量写入 `cache_invalidation_event`（单线程攒批 INSERT，200 条/批）；
   - `stockChange` 日志与事件发布为订单内每个变更商品各一次。
2. 同机压测且 `order_master` 从改造前约 2.4 万行增长到 6 万+ 行，InnoDB 写入与二级索引维护成本上升，`cart` 步骤（代码几乎未改）耗时也从 ~52ms 升到 ~64ms，说明存在数据量增长与环境噪声因素，不能全部归因于新代码。
3. 下单瓶颈本身在数据库写事务：每个订单一个事务，包含购物车读取、SKU 行锁/条件更新预留库存（同一压测 SKU 2118 成为热点行，50/100 并发都在抢这一行）、订单/订单行/库存流水/价格快照/成本分摊等多表写入，连接池默认 10 连接。100 并发相对 50 并发 QPS 仅从 355 升到 368，说明已到热点行锁与单机写入上限，增加并发只会抬高排队延迟。

**调优过程中修复的两个真实缺陷（压测暴露）**：

- **缓存失效器连接池自锁**：初版 `CacheInvalidator` 在 `@TransactionalEventListener(AFTER_COMMIT)` 中用 `REQUIRES_NEW` 新事务写事件表。`AFTER_COMMIT` 阶段外层事务的连接尚未归还连接池，10 个并发订单同时各占 1 条连接又各自申请新连接 → 连接池 10 条全部 `Sleep` 被占用、128 个线程等待，30s 后雪崩 500。修复：失效动作（仅 Redis pipeline）在请求线程同步执行并保证提交后立即生效，事件落库改为独立单线程攒批异步写入，彻底移除 `REQUIRES_NEW`，池自锁消除（回归 50/100 并发错误率 0%）。
- **购物车重复加购误判失败**：`CartService.addBook/addClothing` 原判断 `if (upserted != 1) throw INTERNAL`。MySQL `INSERT ... ON DUPLICATE KEY UPDATE` 命中已有行时 affected rows 为 2（值变化）或 0（未变化），导致失败重试后残留购物车行的会员永久返回 `50001 服务暂时不可用`。修复为不依赖 affected rows，压测中 1,259 次请求仅 1 次偶发 InnoDB 死锁（`Deadlock found when trying to get lock`，由两事务并发写同一唯一索引间隙引起，错误率 0.08%，业务侧可按幂等键重试），修复后同一批会员可持续压测 0 错误。

### 3.4 深分页对比（20 并发，8s）

| 接口 | 方式 | QPS | P50 | P95 | P99 | 错误率 |
|---|---|---|---|---|---|---|
| 会员订单 `GET /api/order`（OFFSET 10000） | 偏移分页 | 139.4 | 139.82ms | 178.48ms | 240.35ms | 0% |
| 会员订单 `GET /api/order`（`cursor=10071`） | **游标分页** | **5,243.4（37.6×）** | 3.33ms | **6.24ms（-96.5%）** | 12.90ms | 0% |
| 管理端订单 `GET /api/admin/order`（OFFSET 10000） | 延迟关联 + 偏移 | 3,057.9 | 5.97ms | 10.19ms | 17.57ms | 0% |
| 管理端订单 `GET /api/admin/order`（`cursor=57503`） | 延迟关联 + 游标 | **4,527.7（+48%）** | 4.03ms | **7.23ms（-29%）** | 12.41ms | 0% |

**分析**：会员订单深分页退化最严重（`OFFSET 10000` 需要扫 2 万行会员订单 + 文件排序丢弃 1 万行），游标分页把代价降为“从锚点倒序取 20 行”，QPS 提升 37 倍、P95 从 178ms 降到 6ms。管理端使用延迟关联后基数已下降（Q4 11ms→2.1ms，见 `sql-optimization.md`），游标再带来 +48% QPS。

**接口计数说明**：`order` 压测在 10s 内每档实际创建 3,594（c50）/ 3,773（c100）笔订单，`order_master` 行数在压测后由 24,000 增至 62,808。压测脚本每轮使用独立 `requestKey` 与 100 个独立会员，无幂等冲突；压测结束后可用 `dev/perf-cleanup.sql` 清理压测数据，或保留用于复测。

## 4. 瓶颈分析

1. **读路径（list/detail）**：缓存命中后瓶颈从 MySQL 转移到 Java JSON 序列化 + JVM GC + 单机 loopback/Node 客户端 CPU。list 在 100 并发达到 8.8k QPS、detail 12.3k QPS，P99 均 < 36ms，单机压测端 CPU 已接近饱和；真实部署（Nginx + 多实例 + 压测机分离）下应用侧仍有扩展空间。
2. **写路径（order）**：瓶颈是数据库事务与热点 SKU 行锁。同一 SKU 的高并发下单在 `book_sku` 条件更新与库存预留上串行化，QPS 与并发几乎无关（50→100 并发 QPS +3.6%，P95 +76%），符合 Amdahl 定律的临界区预期。可演进方向：热点商品库存分段/Redis 预扣（需强一致性补偿，本期不引入分布式组件，写入架构演进路线）；连接池本地为默认 10，生产 profile 已配置 `DB_POOL_SIZE=30`。
3. **缓存一致性链路**：所有商品变更事件在提交后同步做 1 次 Redis pipeline 失效，异常则落 `FAILED` 事件由定时任务按 10s×attempts 退避重试（最多 5 次后 `DEAD`）。压测期间真实发生过一次 Redis 短暂不可达（477 条 `FAILED`，`last_error=Unable to connect to Redis`），定时补偿在 ~2 分钟内分 50 条/批全部改为 `DONE attempts=2`，验证了“持久化待处理事件并重试失败项”的有效性。
4. **日志与指标**：`app.log` / `biz-events.log` 采用 Logback `AsyncAppender`（队列 8192，不丢日志），避免磁盘同步写阻塞请求线程；`biz-events.log` 保留 30 天按天滚动。

## 5. 结论

- 缓存体系化对**商品列表**收益显著：50 并发 QPS +125%、P95 -50%；100 并发 QPS +144%、P95 -72%。
- **商品详情**在已有缓存基础上完成统一治理（空值防穿透/抖动/热点/命中率指标），性能与基线持平（100 并发 12,288 QPS，P95 13.47ms）。
- **深分页**优化效果最大：会员订单游标分页 QPS 提升 37.6 倍、P95 -96.5%；管理端延迟关联 + 游标 QPS +48%、P95 -29%。
- **下单**接口因写路径新增缓存失效、结构化事件日志与审计落库，QPS 下降 9%~13%，但绝对吞吐仍约 355~368 单/秒（单机单实例），且错误率 0%；该取舍已在验收记录中如实标注，若业务要求写路径零额外开销，可将失效事件异步化/合并（例如按商品合并 100ms 窗口），但会牺牲“变更后立即失效”的强一致展示语义。
- 压测同时暴露并修复了 2 个真实缺陷（失效器 `REQUIRES_NEW` 连接池自锁、购物车重复加购 affected rows 误判），均已回归验证。

## 6. 复现命令

```bash
# 1) 基准数据（可重复执行）与清理
mysql --no-defaults -h 127.0.0.1 -P13306 -umall -pmall_local --default-character-set=utf8mb4 secondhand_mall < dev/perf-seed.sql
python dev/perf-prep.py                       # 生成 .local/perf-bench.json（100 个会员令牌写入 Redis 会话）

# 2) 核心接口（50/100 并发，各 10s）
node dev/bench.mjs --target list   --concurrency 50  --duration 10 --label after-list-c50   --out .local/bench/after-list-c50.json
node dev/bench.mjs --target list   --concurrency 100 --duration 10 --label after-list-c100  --out .local/bench/after-list-c100.json
node dev/bench.mjs --target detail --concurrency 50  --duration 10 --label after-detail-c50 --out .local/bench/after-detail-c50.json
node dev/bench.mjs --target detail --concurrency 100 --duration 10 --label after-detail-c100 --out .local/bench/after-detail-c100.json
node dev/bench.mjs --target order  --concurrency 50  --duration 10 --label after-order-c50  --out .local/bench/after-order-c50.json
node dev/bench.mjs --target order  --concurrency 100 --duration 10 --label after-order-c100 --out .local/bench/after-order-c100.json

# 3) 深分页
node dev/bench.mjs --target orders --path '/api/order?page=501&size=20' --concurrency 20 --duration 8 --label orders-page --out .local/bench/after-orders-page-c20.json
node dev/bench.mjs --target orders --path '/api/order?page=1&size=20&cursor=10071' --concurrency 20 --duration 8 --label orders-cursor --out .local/bench/after-orders-cursor-c20.json
node dev/bench.mjs --target admin-orders --path '/api/admin/order?page=501&size=20' --token "$ATOKEN" --concurrency 20 --duration 8 --out .local/bench/after-admin-orders-page-c20.json
node dev/bench.mjs --target admin-orders --path '/api/admin/order?page=1&size=20&cursor=57503' --token "$ATOKEN" --concurrency 20 --duration 8 --out .local/bench/after-admin-orders-cursor-c20.json

# 4) 清理压测数据
mysql --no-defaults -h 127.0.0.1 -P13306 -umall -pmall_local --default-character-set=utf8mb4 secondhand_mall < dev/perf-cleanup.sql
```

> 注：压测完成后已执行 `dev/perf-cleanup.sql` 清理本地压测基准数据（清理后 `product` 28、`member` 2、`order_master` 35），全部压测原始 JSON 保留在 `.local/bench/`。`cursor` 值随数据变化（`cursor` 取目标偏移前一页最后一条的 id + 1 / 上一条 id），复测前用 `dev/perf-prep.py` 输出的 `history.cursorPath` 或 SQL `SELECT id FROM order_master ORDER BY id DESC LIMIT 1 OFFSET 10000` 重新计算。
