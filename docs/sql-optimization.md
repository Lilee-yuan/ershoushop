# 数据库 SQL 审查与优化（阶段十一）

> 环境：MySQL 8.4.9（本机 127.0.0.1:13306，库 `secondhand_mall`）。所有耗时均为 `EXPLAIN ANALYZE` 实测（同一份数据、同一台机器，改造前后各跑一遍），原始输出保存在 `.local/explain-before.txt`、`.local/explain-after.txt`、`.local/explain-after2.txt`。禁止“感觉变快了”式结论：每条 SQL 都给出执行计划、扫描行数与实测耗时对比。

## 1. 测试数据规模

改造前后使用同一份压测基准数据（`dev/perf-seed.sql`，可重复执行）：

| 表 | 规模 | 说明 |
|---|---|---|
| `product` | 2,029 行 | 含 2,000 本 `BENCH-P11-B%` 压测图书 + 1 个下单专用商品 + 演示商品 |
| `book_sku` | 2,049 行 | 每本压测图书 1 个 GOOD SKU |
| `order_master` | 24,000+ 行（改造前 24,000 基准；压测后持续增长） | 其中 `bench-history` 会员 147 有 20,000 笔历史订单（id 71~20070，每 4 笔 1 笔 `CANCELLED`，其余 `COMPLETED`） |
| `price_change_log` | 5,009 行 | 其中 5,000 行为商品 51（SKU 71）调价历史 |
| `ai_call_log` | 2,228 行 | 含 2,000 条 `BENCH_EVENT` |

## 2. 慢查询配置（MySQL 侧）

配置文件：`deploy/mysql/conf.d/slow.cnf`（`docker-compose.prod.yml` 将 `./mysql/conf.d` 只读挂载到容器 `/etc/mysql/conf.d`，MySQL 镜像启动时自动加载该目录下 `.cnf`）。核心配置：

```ini
[mysqld]
slow_query_log = ON
long_query_time = 0.5
log_output = TABLE
```

- 阈值 0.5s，输出到 `mysql.slow_log` 表，便于 SQL 直接统计（`SELECT start_time, query_time, rows_examined, sql_text FROM mysql.slow_log ORDER BY start_time DESC`），避免容器内慢日志文件随容器重建丢失。
- 本地演练等价命令（已验证）：

```sql
SET GLOBAL slow_query_log = ON;
SET GLOBAL long_query_time = 0.5;
SET GLOBAL log_output = 'TABLE';
SELECT SLEEP(0.7);
SELECT query_time, rows_examined, sql_text FROM mysql.slow_log ORDER BY start_time DESC LIMIT 1;
-- 实测记录到 SLEEP(0.7)：query_time=0.706263
```

## 3. 新增二级索引（Flyway V12）

迁移脚本：`backend/mall-boot/src/main/resources/db/migration/V12__ops_perf_indexes.sql`（已执行，`flyway_schema_history` version=12 success=1；未改动 V1~V11）。除新建缓存失效事件表 `cache_invalidation_event`（含 `idx_cie_retry(status,next_retry_at)`）外，新增索引：

| 表 | 索引 | 列 | 对应查询 |
|---|---|---|---|
| `order_master` | `idx_order_member_status` | `(member_id, status, id)` | 会员订单按状态筛选 + 倒序分页（取消/完成列表首页） |
| `order_master` | `idx_order_status_id` | `(status, id)` | 管理端按状态筛选 + id 倒序（覆盖索引，免排序回表） |
| `ai_call_log` | `idx_acl_scene_time` | `(scene, created_at)` | 当日按场景统计 AI 成本（`mall_ai_cost_today`）、成本报表 |
| `ai_call_log` | `idx_acl_created` | `(created_at)` | 按时间范围清理/统计调用日志 |
| `price_adjust_task` | `idx_pat_status_id` | `(status, id)` | 管理端调价单按状态筛选倒序分页 |
| `balance_log` | `idx_balance_member_time` | `(member_id, created_at, id)` | 会员余额流水按时间倒序 |
| `price_change_log` | `idx_pcl_product_sku_time` | `(product_id, sku_id, created_at)` | 商品/SKU 价格历史曲线（倒序取最近 N 条） |

原有 `ix_member_orders(member_id, id)`、`idx_order_status(status)`、`idx_catalog_new(status, deleted, published_at, id)`、全文索引 `ft_product_title(title, sub_title)` 等保留。

## 4. 核心 SQL 逐条审查（EXPLAIN ANALYZE 前后对比）

> 采集方式：修改代码/加索引前运行 `.local/explain-before.sql`，加索引与改 SQL 后运行 `.local/explain-after.sql` / `.local/explain-after2.sql`；均为 `EXPLAIN ANALYZE` 真实执行耗时（非优化器估算）。

| # | 业务 SQL | 改造前执行计划与耗时 | 改造后执行计划与耗时 | 结论 |
|---|---|---|---|---|
| Q5 | 商品列表：`SELECT ... FROM product WHERE status='ON_SALE' AND deleted=0 ORDER BY published_at DESC, id DESC LIMIT 20` | Covering index lookup `idx_catalog_new` 0.031ms（走覆盖索引，无排序无回表） | 同左 0.037ms | 已最优，无需改动（列表接口慢在重复计算与序列化，由缓存解决，见 benchmark.md） |
| Q6 | 商品搜索：`MATCH(title,sub_title) AGAINST(? IN BOOLEAN MODE)` 后按 `published_at` 排序、左连接 `book_sku` 聚合最低价 | 全文索引命中 400 行 → Sort → 物化 `book_sku` 2,019 行聚合 min：3.87ms | 同左 3.33ms | 计划合理（全文索引覆盖过滤，物化只做一次）；搜索热点由 Redis 列表/搜索缓存承担（TTL 2min + 版本号失效） |
| Q7 | 价格历史：`SELECT ... FROM price_change_log WHERE product_id=? AND sku_id=? AND created_at >= ? ORDER BY created_at DESC LIMIT 100` | **全表扫描** `price_change_log` 5,008 行 + 排序：**7.71ms**；旧 SQL 还带不可缓存子查询导致逐行 5,000 次索引查找 | 走 `idx_pcl_product_sku_time(product_id,sku_id,created_at)` 倒序索引查找 100 行：**0.249ms**（**-96.8%**，表扫描→索引查找） | 已优化：新增联合索引 + 改写 `PricingOrderService.history` 为 `ORDER BY created_at DESC, id DESC LIMIT ?`（正序返回时内存反转，曲线仍按时间升序） |
| Q8 | AI 当日成本：`SELECT COALESCE(SUM(cost),0) FROM ai_call_log WHERE scene LIKE 'PRICE%' AND created_at >= CURDATE()` | **全表扫描** `ai_call_log` 2,228 行后过滤：0.556ms | 走 `idx_acl_scene_time` 索引范围扫描 162 行（Index range scan + index condition）：**0.205ms**（扫描行数 2,228 → 162，**-64%** 耗时） | 已优化：新增 `(scene, created_at)` 索引；`AiCostMetrics` 另有 10s 内存缓存避免每次抓取打库 |
| Q7b/Q10 | 调价单列表：`price_adjust_task` JOIN `product` 倒序分页（管理端 `GET /api/admin/pricing/orders`） | 原 `SELECT t.*, p.* FROM price_adjust_task t JOIN product p ... ORDER BY t.id DESC LIMIT ? OFFSET ?`，每行回表取宽字段后再排序丢弃 | 延迟关联：内层 `SELECT t.id FROM price_adjust_task t ... ORDER BY t.id DESC LIMIT ? OFFSET ?`（覆盖索引 PRIMARY 倒序）再按 id 回表 20 行：0.169ms | 已优化：`PricingOrderService.listOrders` 改延迟关联；按状态筛选可走 `idx_pat_status_id` |
| Q9 | 余额流水：`WHERE member_id=? ORDER BY created_at DESC LIMIT 20` | 走 `member_id` 索引：0.14ms | 新增 `idx_balance_member_time(member_id, created_at, id)` 后可按时间倒序直接取，无需排序：0.0096ms | 已补充复合索引（数据量小，收益有限，随数据增长体现） |
| Q2c/Q2d | 会员订单按状态筛选第一页：`WHERE member_id=? AND status='CANCELLED' ORDER BY id DESC LIMIT 20` | `IGNORE INDEX(idx_order_member_status)` 模拟旧索引：走 `ix_member_orders(member_id)` 倒序扫描 77 行后 Filter：0.164ms（会员订单多时需扫到所有 CANCELLED 前） | 走新索引 `idx_order_member_status(member_id,status,id)` 倒序查找 20 行：0.223ms（本样本 CANCELLED 占 1/4，扫描量小；取消单占比越低收益越大，最坏从“扫描全部会员订单”降为“只扫目标状态”） | 已优化：覆盖“会员 + 状态 + id”组合 |

## 5. 深分页专项

### 5.1 会员订单列表（`GET /api/order`）

- **方案**：保留原 `page/size` 偏移分页（首屏兼容），新增可选 `cursor` 参数（游标 = 上一页最后一条订单 `id`，查询条件 `id < ? ORDER BY id DESC LIMIT ?`，即 keyset 分页）；`OrderService.list(user,status,cursor,page,size)` 在 `cursor != null` 时完全不再计算 OFFSET。
- **EXPLAIN 对比**（会员 147 共 20,000 单，`status='COMPLETED'` 占 3/4）：

| 场景 | 执行计划 | 实测耗时 |
|---|---|---|
| Q1 改造前/后：`WHERE member_id=147 AND status='COMPLETED' ORDER BY id DESC LIMIT 20 OFFSET 10000` | 优化器仍选 `member_id` 索引（预估扫描 14,147 行）→ Sort(id DESC) → Limit/Offset：实际读 20,000 行、过滤出 15,000 行、排序 10,020 行 | 28.4ms（改造前）→ 29.8ms（加索引后）——**未改善** |
| Q2 游标：`WHERE member_id=147 AND status='COMPLETED' AND id < 19900 ORDER BY id DESC LIMIT 20` | Index range scan `PRIMARY` over `(id < 19900)` (reverse)，仅检查 27 行即凑满 20 条 | **0.06ms** |

- **为什么 Q1 加了 `idx_order_member_status` 仍不走？** 该会员 `COMPLETED` 占比 75%，`(member_id,status)` 选择性差，优化器估算走旧的 `member_id` 索引更便宜；且 `ORDER BY id DESC` 与二级索引顺序不一致，仍需排序全部匹配行再丢弃前 10,000 行——这是 OFFSET 深分页的本质问题，不是索引能根治的。**正解是游标分页（Q2）**：锚点之后只读 20 行，代价与页码无关（从顶部开始 `id < 极大值` 时 Q2e 为 2.56ms，仍远优于深 offset）。
- **接口实测**（同一会员，20 并发持续 8s，`dev/bench.mjs --target orders`）：

| 请求 | QPS | P50 | P95 | 错误率 |
|---|---|---|---|---|
| 偏移深分页 `GET /api/order?page=501&size=20`（OFFSET 10000） | 139.4 | 139.82ms | 178.48ms | 0% |
| 游标分页 `GET /api/order?page=1&size=20&cursor=10071` | **5,243.4（37.6×）** | 3.33ms | **6.24ms（-96.5%）** | 0% |

- **数据一致性验证**：`page=102&size=20` 与 `cursor=18051` 返回的订单 id 序列完全一致（`['18050','18049',...]`）；游标为排他条件（传上一页最后一条 id 即得下一页）。

### 5.2 管理端订单列表（`GET /api/admin/order`）

- **方案**：① 延迟关联改写（`AdminTradeController.list`）：内层仅按条件取 `id` 分页（覆盖索引，不取宽字段），外层 JOIN 回表取 20 行；② 新增可选 `cursor` 参数，内层用 `id < ?` 替代 OFFSET。
- **EXPLAIN 对比**：

| 场景 | 执行计划 | 实测耗时 |
|---|---|---|
| Q3 无状态深分页改造前：`ORDER BY id DESC LIMIT 20 OFFSET 10000` | `PRIMARY` 倒序索引扫描 10,020 行后丢弃 10,000 行 | 2.86ms |
| Q3 延迟关联后 | 内层 Covering index scan `PRIMARY` 10,020 行（1.78ms）→ 外层对 20 个 id 单行主键查找（各 0.0015ms） | **1.89ms（-34%）** |
| Q4 按状态深分页改造前：`WHERE status='CANCELLED' ORDER BY id DESC LIMIT 20 OFFSET 4000` | 走 `status` 索引取 5,002 行 → Sort(id DESC) → 取 4,020 行 → 回表 20 行 | 11.0ms |
| Q4b 仅加索引、仍用原非延迟 SQL | 走 `status` 索引 5,002 行 → 排序 4,020 行后**对 20 行回表** | 10.3ms |
| Q4 延迟关联 + 新索引 `idx_order_status_id` | 内层走 `status` 索引覆盖 5,002 行、排序 4,020 行（1.95ms）→ 外层 20 次主键查找 | **2.1ms（-81%）** |
| Q4d 强制 `FORCE INDEX(idx_order_status_id)` 覆盖索引倒序 | 覆盖索引 `(status,id)` 倒序直接取 4,020 行，天然无需排序 | **1.35ms** |
| Q4c 状态 + 游标 `WHERE status='CANCELLED' AND id < 15000 ORDER BY id DESC LIMIT 20` | 延迟关联，内层 `PRIMARY` 倒序仅检查 78 行得 20 条 CANCELED | **0.152ms** |

- **接口实测**（管理端 20 并发 8s，`--target admin-orders`）：

| 请求 | QPS | P50 | P95 | 错误率 |
|---|---|---|---|---|
| 偏移 `GET /api/admin/order?page=501&size=20`（延迟关联，OFFSET 10000） | 3,057.9 | 5.97ms | 10.19ms | 0% |
| 游标 `GET /api/admin/order?page=1&size=20&cursor=57503` | **4,527.7（+48%）** | 4.03ms | **7.23ms（-29%）** | 0% |

- **一致性验证**：`GET /api/admin/order?page=1&size=20` 最后一条 id=41607，传 `cursor=41607` 下一页首条为 41606，与偏移分页连续；`status=CANCELLED&cursor=15000` 返回全部 `< 15000` 且状态均为 `CANCELLED`。

### 5.3 其他列表

- 商品列表深分页 Q11：`LIMIT 20 OFFSET 1000` 走 `idx_catalog_new` 覆盖索引扫描 1,020 行 0.359ms，配合 `CacheService` 对列表分页 key 缓存（2min + 版本号），无需游标化。
- 调价单列表：延迟关联已落地（Q10），并新增 `cursor` 支持按 `status` 过滤索引。

## 6. 索引使用与优化结论

1. **索引原则**：只对“高频 + 扫描行数大 + 选择性可接受”的查询补索引。Q7（价格历史）、Q8（AI 成本）是典型的“缺索引导致全表扫描”，加索引后耗时分别下降 96.8% / 63%，扫描行数 5,008→100、2,228→162。
2. **复合索引列序**：等值列在前、排序列在后（`(member_id, status, id)`、`(product_id, sku_id, created_at)`、`(scene, created_at)`），使过滤 + 倒序 LIMIT 能单索引完成。
3. **延迟关联**：管理端宽表列表分页只取主键再回表，避免“先回表取整行再排序丢弃”，Q4 从 11.0ms → 2.1ms。
4. **深分页正解是游标（keyset）而非继续叠索引**：Q1 在 75% 状态占比下优化器不会选低选择性复合索引，且 OFFSET 必须排序丢弃 N 行；游标把 28ms 级降为 0.06ms，接口 P95 从 178ms 降至 6.2ms。
5. **缓存与 SQL 分工**：列表/搜索/详情/首页/热销等读多写少查询由 Redis 缓存承担（见 `docs/architecture.md` 缓存清单）；缓存只加速展示，结算（下单/支付/扣库存）始终以数据库条件写入与 `SELECT ... FOR UPDATE`/乐观条件更新为准，不复用展示缓存价格与库存。
6. **后续建议**（未在本次实施，写入架构演进路线）：订单量继续增长后可对 `order_master` 做按年/按月归档或分区；管理端导出类需求走离线从库；`product` 全文检索数据量更大时可引入独立检索引擎（当前 2 万级数据 MySQL FULLTEXT 实测 3ms 内足够）。
