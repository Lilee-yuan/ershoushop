# 遗留系统对接与对账方案

## 概述

回收业务通过适配层对接公司已有的图书回收系统与图书数据库。本仓库不直连遗留系统，统一走 Adapter 接口。

```
外部图书数据库 ──ExternalBookDataService──┐
                                          ├──> mall-recycle（回收流程）
外部图书回收系统 ─ExternalRecycleSystemService─┘
```

## 适配层接口与实现

| 接口 | 职责 | Mock 实现 | Legacy 实现 |
|---|---|---|---|
| `ExternalBookDataService` | 查 ISBN 主数据（书名/作者/出版社） | `MockExternalBookDataService`（内置示例书目） | `LegacyExternalBookDataService`（HTTP + 签名） |
| `ExternalRecycleSystemService` | 提交回收单 / 查询回收状态 | `MockExternalRecycleSystemService`（内存模拟） | `LegacyExternalRecycleSystemService`（HTTP） |

切换方式：`recycle.external.mock=true`（默认，mock）→ `false`（legacy）。Legacy 目标地址与签名密钥走配置：

```
recycle.external.book-data.url=http://legacy-book-db.internal
recycle.external.book-data.sign-key=***
recycle.external.recycle-system.url=http://legacy-recycle.internal
```

## 状态映射表

本地回收单与遗留系统回收单的状态对应关系（用于对账）：

| 本地状态 | 含义 | 遗留系统状态 | 对账说明 |
|---|---|---|---|
| SUBMITTED | 已提交 | SUBMITTED | 提交成功即一致 |
| COLLECTED | 已取件 | COLLECTED | 上门取件完成后同步 |
| QUALITY_CHECKING | 质检中 | CHECKING | 质检开始同步 |
| PRICED | 待用户确认 | PRICED | 质检定价完成后同步 |
| USER_CONFIRMED | 用户已确认 | CONFIRMED | 用户确认后同步 |
| USER_REJECTED | 用户已拒绝 | REJECTED | 用户拒绝后同步 |
| SETTLED | 已结算 | SETTLED | 余额入账后同步 |
| RETURNING / RETURNED | 退回中 / 已退回 | RETURNING / RETURNED | 退回流程同步 |

## Resilience 思路（超时 / 重试 / 降级）

1. **超时**：连接超时 2s、读超时 3s，避免遗留系统拖垮主流程。
2. **重试**：网络抖动时指数退避重试 1~2 次（可引入 resilience4j，本阶段为控制依赖未强制引入）。
3. **降级**：
   - `ExternalBookDataService` 超时/异常 → 降级到本地 `book_isbn_master` 查询；仍未命中标记"未知 ISBN"留待质检补录。
   - `ExternalRecycleSystemService` 提交失败 → 回退本地单号（`LEGACY-` 前缀），状态查询失败 → 返回 `UNKNOWN` 留待对账。

## 失败补偿方案

| 场景 | 补偿动作 |
|---|---|
| 提交到遗留系统失败 | 本地单号兜底，定时对账任务重推 |
| 状态查询返回 UNKNOWN | 标记对账挂起，人工/定时补查 |
| 双方状态不一致 | 以本地库为准，人工仲裁后修正 |
| 结算后遗留系统未同步 | 幂等重推 SETTLED 状态 |

## 回收入库联动

质检通过且用户确认后：

- **图书**：关联已有 `book_isbn_master` → 挂到已有 `book_sku` 加库存（同 ISBN 二次回收累加，不新建商品）；无主数据 → 新建 `book_isbn_master`（PENDING）+ `product`（DRAFT）+ `book_sku`。
- **服装**：生成 `product`（DRAFT）+ `clothing_item`（PENDING），等待阶段八/九 AI 处理与人工审核后上架。

## 约束

- 余额变动必须 `balance_log` 双写审计，禁止只改余额。
- 状态机流转禁止跳跃（如 SUBMITTED 直接 SETTLED）。
- 金额统一 `BigDecimal`，四舍五入保留两位。
