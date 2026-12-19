# 阶段十 · AI 智能定价演示手册

本手册用于在本地环境完整跑通「因子快照 → 三层定价引擎 → 试算/调价单 → 显式启用 → 异常单处理 → 人工改价冲突 → 回测与自动开关 → 策略周报 → 回收联动 → FIFO 成本分摊」，并给出每一步的预期结果对照表。

> 结构迁移在 `backend/mall-boot/src/main/resources/db/migration/V11__pricing_engine.sql`（Flyway 自动执行，已执行脚本不再改写）；演示数据全部放在独立的 `dev/pricing-demo.sql`，不进入 Flyway。

## 1. 环境与启动

| 项 | 值 |
|---|---|
| 后端端口 | `18081`（`./dev/start-local.ps1` 会自动启动 MySQL 13306 / Redis 16379、应用 Flyway 并加载 jar） |
| AI 模式 | `AI_MOCK=true`（`MockLlmClient` 模拟 L3 异常识别与周报生成，调用照常写入 `ai_call_log`） |
| 管理员 | `local-admin` / `7421d602f7d141f3a56f1decba445f9d` |
| 接口文档 | http://127.0.0.1:18081/swagger-ui/index.html （可直接用 Bearer 令牌试调 `POST /api/admin/pricing/preview`） |
| 管理端 | `npm.cmd --prefix admin-web run dev` 后登录，新标签页「智能定价」 |

首次使用或重置演示状态（**仅本地开发库**）：

```powershell
# 1) 导入演示数据（可重复执行：会清理并重建 8 个 DEMO-P10-% 商品、28 笔 DEMO10-% 成交）
$env:MYSQL_PWD = 'mall_local'
Get-Content -Raw -Encoding UTF8 dev/pricing-demo.sql | mysql --no-defaults -h 127.0.0.1 -P13306 -umall --default-character-set=utf8mb4 secondhand_mall

# 2) 重置策略与定价流水（让脚本从「未回测、仅试算」的初始态开始）
mysql --no-defaults -h 127.0.0.1 -P13306 -umall --default-character-set=utf8mb4 secondhand_mall -e "UPDATE pricing_policy SET auto_enabled=0, backtest_passed=0, last_backtest_json=NULL, last_backtest_at=NULL WHERE id=1; DELETE FROM price_adjust_task; DELETE FROM price_change_log; DELETE FROM pricing_report; DELETE FROM price_factor_snapshot; DELETE FROM ai_call_log WHERE scene LIKE 'PRICE%';"

# 3) 清空商城详情缓存（仅当之前调过价、而演示数据是从 SQL 重置时必要）
.local/redis/Redis-7.4.11-Windows-x64-msys2/redis-cli.exe -p 16379 FLUSHDB
```

`dev/pricing-demo.sql` 末尾的 `SELECT` 会输出本次导入生成的主键。最近一次导入为：滞销 `43/64`、热销 `44/65`、统计 `45/66`、偏差 `46/67`、低毛利 `47/68`、AI 异常 `48/69`、服装 `49`、积压 `50/70`（`productId/skuId`）。

## 2. 一键验收脚本

```powershell
python dev/pricing-verify.py
```

脚本仅用 Python 标准库，自动完成下方第 3~11 节的全部步骤并逐项断言。初始态下预期输出：

```
================ 验收结果：PASS 53 / FAIL 0 ================
```

若重新导入过演示数据导致主键变化，用环境变量覆盖：`DEMO_SLOW=新商品ID`、`DEMO_SLOW_SKU=新SKU` 等（见脚本头部 `DEMO` 字典）。脚本假设处于第 1 节重置后的初始态；重复执行前请再次执行重置与清缓存。

## 3. 演示对象与试算预期（`POST /api/admin/pricing/preview`）

试算接口只读：不写价格、不写 `price_change_log`、不落调价单（返回 `preview=true`、`written=false`）。

| 场景 | 商品/SKU | 构造 | 关键三层结果（预期） |
|---|---|---|---|
| SLOW 滞销 | 43 / 64 | 图书 GOOD，现价 100，成本 80×3 库龄 150 天，无成交 | L1 成本合计 85 → 基准 `85÷0.8=106.25` → 库龄超 90 天满 2 档 ×0.90 → **95.63**，毛利率 11.12%；L2 样本 0 `<12` → `coldStart=true` 回退纯规则；偏差 4.37% 未超 30%；L3 正常 → 建议 **95.63**，`reasonCode=SLOW_MOVING`，`manual=false` |
| HOT 热销 | 44 / 65 | 现价 106.25，成本 80×3 库龄 10 天，近 30 天 11 笔成交 | L1 基准 106.25 × 热销 1.10 = 116.88；样本 11 `<12` 仍冷启动；热销上调另限 10%：`106.25×1.10=116.875` 向下取整 → **116.87**，`limitedBy=HOT_UP_LIMIT`，涨幅 10.00%；`reasonCode=HOT_SALE` |
| L2 统计 | 45 / 66 | 现价 100，成本 75 库龄 20 天，近 90 天 17 笔净成交（前 60 天 14 笔 + 后 30 天 3 笔） | L1 100.00；L2 生效：P25/P50/P75 = 96 / 104 / 110，权重 0.5：`100×0.5+104×0.5=102.00`，`source=L2_BLEND`，不与底价 86.96 冲突 → 建议 **102.00**，`reasonCode=NORMAL` |
| DEV 偏差挂起 | 46 / 67 | 现价 100，成本 107+5 → 基准 140 | 未限幅确定性价 140，相对现价偏差 **40% > 30%** → 直接挂起：`manual=true`，`reasonCode=DEVIATION_LIMIT`；即使 L3 判断正常也转人工。限幅后展示建议 115.00（仅记录，不可自动执行） |
| LOWM 低毛利 | 47 / 68 | 现价 125，ACCEPTABLE，成本 100 | 基准 131.25 × 品相 0.85 = **111.56**，毛利率 5.88% `< 8%` → `LOW_MARGIN` 转人工（`flags` 含 `LOW_MARGIN_FINAL`） |
| AI 异常书 | 48 / 69 | 现价 100，成本 82+5 → 108.75 | 正常试算 **108.75**（+8.75%）`manual=false`；接口入参 `mockAnomaly=true`（或 `run` 传 `mockAnomalyProductIds:[48]`）时 L3 返回异常 → `manual=true`，`reasonCode=AI_ANOMALY`，建议价仍为 **108.75**（模型不改价） |
| CLOTH 服装 | 49 | 一物一品外套 GOOD，现价 79，成本 50 入库 3 天 | (50+5)÷0.8×1.0 = **68.75**；同类成交样本 1 `<12` 冷启动；`reasonCode=NORMAL` |
| OVER 积压 | 50 / 70 | 现价 90，成本 50×6 库龄 5 天，近 30 天 0 成交 | L1 规则价 **68.75**（偏差 23.61% 未挂起），但触及每日累计降幅 15% 下限 `90×0.85=76.50` → `limitedBy=DAILY_DOWN_LIMIT`，建议 **76.50**（-15.00%） |

## 4. 因子快照与每日建议单（默认只试算）

管理端「智能定价」页顶部按钮，或接口：

```powershell
$h = @{ Authorization = "Bearer $token"; 'Content-Type' = 'application/json' }
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18081/api/admin/pricing/snapshot -Headers $h -Body '{}'
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:18081/api/admin/pricing/run -Headers $h -Body '{"mockAnomalyProductIds":[48]}'
```

预期：

| 步骤 | 预期结果 |
|---|---|
| `POST /snapshot` | `objects=34, coldStart=33, ruleObjects=1`；`price_factor_snapshot` 当日 34 行：库存量、库龄天数、近 30/90 天销量、同 ISBN/同类目 90 天净成交均价与样本数、回收成本（剩余批次加权）、市场参考价（Mock 行情 × `marketFactor`）、`cold_start`（样本 < 12） |
| `POST /run`（首次） | `created=34, refreshed=0, applied=0, pending=5, manualReview=29, autoEnabled=false`（5 个试算单 = 滞销/热销/统计/积压/服装；29 个转人工中 26 个因历史商品缺成本批次 `MISSING_COST`，另 3 个为 DEV/LOWM/AI） |
| 实际价格 | 试算不写价：`GET /api/product/43` 仍为 100.00（SKU 64）、`/api/product/44` 仍为 106.25、`price_change_log` 0 条 |
| 同日重跑（不带模拟异常） | `created=0, refreshed=34, skipped=0`，调价单总数仍 34；AI 异常单保持 `MANUAL_REVIEW/AI_ANOMALY`（演示注入信号当日粘性）；仍 0 条价格变更日志 |
| 调价单解释 | `GET /api/admin/pricing/orders/{id}` 的 `explain` 含 `l1`（公式、各因子、毛利率/底价校验）、`l2`（分位、权重、加权、冲突校验）、`l3`（模板版本、异常标记与理由）、`deterministic`（偏差校验）、`smoothing`（当日开盘价、允许区间、限幅原因）、`flags/manualReasons` |

## 5. 显式启用与商品展示价

对试算单执行 `POST /api/admin/pricing/orders/{id}/apply`（管理端列表「显式启用」/详情页按钮）：

| 操作 | 预期结果 |
|---|---|
| 启用滞销单（43） | `status=APPLIED, appliedPrice=95.63`；`book_sku#64` 与 `product#43` 展示价同步 95.63；商城详情 `GET /api/product/43` 立即返回 95.63（已清 `mall:cache:detail:43` 与 `mall:cache:home`）；`price_change_log` 记录 `RULE`、`pricing_object=BOOK_SKU`、`adjust_task_id` |
| 启用热销单（44） | 106.25 → **116.87**（+9.995% ≤ 10%）；`book_sku#65`（version+1）、`product#44` 同步 |
| 重复启用已生效单 | 返回 `20001 调价单已生效，不重复执行（同日不重复调价）` |
| 启用服装一次性出价单（49） | 仅 `product#49.sale_price` 79.00 → 68.75（一物一品无 SKU）；“服装仅更新在库单品” |

## 6. 异常单处理（采纳 / 忽略 / 改价）

仅 `MANUAL_REVIEW` 且未处理的单可处理：`POST /api/admin/pricing/orders/{id}/resolve {action, price?, note?}`。

| 异常单 | 操作 | 预期结果 |
|---|---|---|
| AI 异常（48，`AI_ANOMALY`） | `{"action":"ADOPT","note":"..."}` | `APPLIED`，`appliedPrice=108.75`，`resolution=ADOPT`，写入 `resolved_by/resolved_at`；商品详情价 108.75 |
| 低毛利（47，`LOW_MARGIN`） | `{"action":"IGNORE"}` | `status=IGNORED`，`resolution=IGNORE`，价格保持 125.00，不写价格日志 |
| 偏差挂起（46，`DEVIATION_LIMIT`） | `{"action":"REPRICE","price":104.5}` | `APPLIED`，`appliedPrice=104.50`，`resolution=REPRICE`，日志 `trigger_type=MANUAL`；`price=0` 返回 `10001 改价必须提供大于 0 的价格` |
| 已处理异常单再次提交 | 任意 | `20001 异常单已处理，不可重复操作` |

## 7. 人工改价不被旧任务覆盖 + 冲突重算

1. 人工改价：`POST /api/admin/pricing/manual-price {"productId":45,"skuId":66,"price":99,"reason":"冲突演示"}` → 100.00 → 99.00，写 `MANUAL` 日志（`adjust_task_id=NULL`）。
2. 此时对当日仍为 `PENDING` 的旧统计调价单执行 `/apply` → **返回 `20001 价格已发生变化（原价 100.00，当前价 99.00），旧调价单不覆盖当前价，已作废，请重算后再执行`**；`book_sku#66` 仍为 99.00；调价单状态置 `CONFLICT`。
3. 再次 `POST /run` → 该对象 `outcome=CONFLICT_RECALC`：同日同对象原位重算（不新建单），`originalPrice=99.00`、`suggestedPrice=102.00`、状态回到 `PENDING`，`resolution_note` 记录「原价已变化，按当前价重算」；现价仍为 99.00。

## 8. 回测、自动执行开关与自动生效

| 步骤 | 预期结果 |
|---|---|
| 回测未通过时 `POST /auto {"enabled":true}` | `10001 回测未通过或尚未运行回测，不能开启自动执行（先运行回测）` |
| `POST /backtest` | 前 60 天训练 / 后 30 天验证；演示数据实测：`deals90d=30, validationSamples=16, coveredSamples=14, coverage=0.8750, coldStartSamples=11, ruleMape=0.0235, modelMape=0.0225, improvement=0.0010, passed=true`，并给出文字说明 `note`；结果存入 `pricing_policy.last_backtest_json` |
| `POST /auto {"enabled":true}` | `autoEnabled=true, backtestPassed=true`（关闭同理） |
| 开启后 `POST /run` | 正常单自动生效：统计单（45）99.00 → **102.00**，`status=APPLIED`，`appliedPrice=102.00`，`resolution_note=自动执行已生效`；日志 `trigger_type=MODEL`（统计层加权生效）且 `adjust_task_id` 指向该单 |
| 同日再 `POST /run` | 该单 `outcome=SKIPPED`，不重复调价 |

## 9. 策略周报（SCENE=PRICE_REPORT）

`POST /api/admin/pricing/reports {"start":"2026-12-10","end":"2026-12-16"}`（省略日期默认近 7 天；定时任务每周一 03:00 生成上一周）：

- 返回 `reportType=WEEKLY`、`scene=PRICE_REPORT`、`model=mock-model`、`templateVersion=PRICE_REPORT@v1`、`markdown`。
- Markdown 含「# 定价策略周报」「## 本周概览 / 调价执行分析 / 销售与库存周转 / 异常与风险 / 下周建议」，汇总调价单数量与状态、上调/下调/人工次数、销量环比、库存与库龄、异常单与回测指标。
- `GET /api/admin/pricing/reports?page=1&size=10` 列表可查，`GET /reports/{id}` 取回完整正文存档（`pricing_report.markdown`）。

## 10. 回收联动与报价冻结

回收估价读取「上个已完成周期」的快照（`MAX(business_date) WHERE business_date < CURDATE()`），不读取当日未完成周期：

1. 先为上一业务日生成快照：`POST /api/admin/pricing/snapshot {"businessDate":"2026-12-15"}`（或直接使用定时任务每日 02:00 生成的历史快照）。
2. `GET /api/admin/recycle/link-preview?isbn=...` 预期：

| ISBN | 场景 | 上个周期库存 / 近 30 天销量 | 联动系数 |
|---|---|---|---|
| 9789900000102 | 热销（HOT） | 3 / 11 | **1.05**（库存 < 4 且销量 ≥ 3） |
| 9789900000107 | 积压（OVER） | 6 / 0 | **0.85**（库存 ≥ 4 且销量 < 3） |
| 9789900000101 | 滞销但库存不高（SLOW） | 3 / 0 | 1.00（正常） |

3. 会员创建回收单（`POST /api/recycle/order`，`items` 依次为上述三本图书 GOOD + 一件服装）实测预估回收价：热销 6.30（基础 6.00×1.05）、积压 5.10（6.00×0.85）、服装 6.00（中性）；`recycle_price_rule` 的规则仍由阶段六引擎读取并按联动后的行情系数计算。
4. 管理端质检（`inspect` 结果 `PASS` + `complete` → `PRICED`）后，会员 `POST /api/recycle/order/{id}/confirm-accept` → 状态 `USER_CONFIRMED`，此时 `recycle_item.priced_at` 写入时间，之后快照变化不再重算已确认报价（冻结）。
5. 阈值可配：`pricing_policy.recycle_overstock_stock`（默认 4）、`recycle_hot_sales`（默认 3），或 `application.yml` 的 `recycle.link.*` 兜底。

## 11. 成本批次与 FIFO 出库分摊

- 成本批次 `price_cost_batch`：回收结算入库（`RecycleAdminService` 回写 `recycle_item.product_id/sku_id/item_code` 并写 `source_type='RECYCLE'` 批次）、演示脚本（`MANUAL`）都会生成批次；快照成本 = 剩余批次加权平均，库龄 = 最早剩余批次入库日至业务日。
- 支付消耗库存时（`PayService` 发布 `StockConsumedEvent`），`PricingFactorService.consumeFifo` 按 `inbound_date, id` 升序扣减并写 `price_cost_issue` 明细。
- 实测（演示积压书 50/70）：库存 6、批次 `50.00×6`；会员加购 1 件下单并支付（`POST /api/order` → `/pay` → `/api/pay/notify success=true`）后：`book_sku#70.stock_qty` 6→5，批次 `qty_remaining` 6→5，`price_cost_issue` 新增 1 行 `qty=1, unit_cost=50.00, amount=50.00, order_item_id=订单明细ID`；订单状态 `PAID`。

## 12. 调用日志与审计

- 每次 L3 异常识别（`PRICE_ANOMALY`）与周报生成（`PRICE_REPORT`）都会写入 `ai_call_log`：含 `scene`、`prompt_version`（`PRICE_ANOMALY@v1` / `PRICE_REPORT@v1`）、`provider/model`、token、耗时、`success`、`mock=1`，定价调用 `task_id` 为空。
- 验收运行后统计：`PRICE_ANOMALY` 161 次全部成功，`PRICE_REPORT` 1 次成功。
- `price_change_log` 记录每一次真实改价：`trigger_type` 为 `RULE`（纯规则）、`MODEL`（统计层加权生效）、`MANUAL`（人工改价/异常单改价/采纳）；带 `pricing_object`（`BOOK_SKU`/`CLOTHING_ITEM`）、`adjust_task_id`、`business_date`、`item_code`。
- 最终演示状态：调价单 `APPLIED 7 / IGNORED 1 / MANUAL_REVIEW 26`；价格变更日志 8 条（43、44、48、46、50、49 各 1 条，45 两条：人工 100→99 与统计 99→102）。

## 13. 管理端「智能定价」页面

`admin-web/src/PricingWorkbench.vue` + `PricingExplain.vue`（`App.vue` 新增「智能定价」标签页）：

- 策略状态卡（自动开关、回测门禁、覆盖率、MAPE、行情系数）与「运行回测 / 开启自动执行 / 关闭」按钮；
- 策略参数表单（履约成本、目标/最低毛利率、偏差阈值、日限幅、热销限幅、库龄阶梯、热销阈值、L2 样本阈值与权重、行情系数、品相系数、回收联动阈值）保存；
- 快照 / 建议单操作（业务日、模拟异常商品 ID）；
- 价格试算表单 → 三层明细卡片（L1 公式与因子、L2 分位与加权、确定性守卫、限幅、L3 标记与理由）；
- 调价单列表（状态/日期/商品筛选、分页）与详情（三层贡献可解释展示、显式启用、异常单采纳/忽略/改价）；
- 单品/SKU 价格历史（SVG 折线 + 变更明细表）；
- 策略周报生成、列表与 Markdown 正文查看；
- 人工改价与服装入库一次性出价。

构建：`npm.cmd --prefix admin-web run build`（`vue-tsc --noEmit && vite build`）通过。

## 14. 常见问题

| 现象 | 原因与处理 |
|---|---|
| 直接用 SQL 把演示价格改回原价后，`/api/product/{id}` 仍是旧价 | 商城详情/首页有 Redis 缓存，需 `redis-cli -p 16379 FLUSHDB` 或通过接口调价/人工改价（服务内自动清缓存） |
| 重新导入 `dev/pricing-demo.sql` 后主键不再是 43~50 | 脚本按自增插入新商品并清理旧演示数据；以脚本末尾 `SELECT` 输出为准，并为 `pricing-verify.py` 设置 `DEMO_*` 环境变量 |
| `POST /auto` 返回「回测未通过或尚未运行回测」 | 默认 `backtest_passed=0`；先 `POST /backtest`，通过后再开启 |
| 历史商品在每日建议单中大量 `MISSING_COST / MANUAL_REVIEW` | 老商品没有成本批次，系统按规则转人工而不臆造成本；演示对象已由 `pricing-demo.sql` 写入成本批次 |
| AI 异常单在重跑后变回试算 | 仅当调价单不是由 `mockAnomalyProductIds` 注入时才会重算；当日注入的异常信号在 `explain.mockAnomaly=true` 中保持粘性（正常重跑不会降级） |
