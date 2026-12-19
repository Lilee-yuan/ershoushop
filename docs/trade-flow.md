# 从结算到退款

[项目首页](../README.md) · [运行与验证](checkout.md) · [数据设计](database-design.md) · [演示视频，2 分 08 秒](media/shiguang-demo.mp4)

## 同一笔订单的四个页面

本地启动后端、MySQL 和 Redis，导入演示数据，使用 uni-app 的 H5 开发预览及运营端走完整个流程。图中账号、收货资料均为虚构数据，使用模拟微信支付。演示视频由这些实际页面和对应的数据库结果配字幕制作。

| 确认价格 | 提交退款申请 | 退回成功 |
| --- | --- | --- |
| ![确认一件商品及价格](media/checkout.png) | ![退款等待商家审核](media/applied.png) | ![会员看到的退款成功结果](media/refunded.png) |

运营端按待审退款筛选。订单 #6 的付款已成功，订单尚未发货，退款申请待审核。详情页禁用发货，后端发货 SQL 也会检查退款状态。

![运营端核对订单和退款申请](media/review.png)

## 结算时序

```mermaid
sequenceDiagram
    autonumber
    actor M as 会员
    participant C as CartService
    participant O as OrderService
    participant D as MySQL
    participant I as CacheInvalidator
    participant R as Redis
    M->>C: GET /api/cart/checkout
    C->>D: 联表读取勾选项、价格和库存
    C-->>M: 可结算行、金额、checkoutToken
    M->>O: POST /api/order，携带请求键、地址 ID、确认值
    O->>D: 开启事务并锁勾选行，查询会员请求键
    alt 键已存在
        O-->>M: 同一确认值和地址 ID 返回原单，否则冲突
    else 首次提交
        O->>D: 校验地址归属，重算可结算清单
        alt 清单变化
            O-->>M: HTTP 409，重新确认
        else 清单一致
            O->>D: 插入订单，条件扣减图书或锁定单件服装
            O->>D: 写明细、预留与流水，仅移除已购项
            O->>I: 同步发布商品变化事件
            I->>D: 同事务插入 PENDING 事件
            O->>D: 提交
            I->>R: 删除详情、首页、热销缓存并递增目录版本
            I-->>D: 独立线程写投递结果，漏写由扫描任务重试
            O-->>M: 订单编号、状态与金额
        end
    end
```

[CartSnapshot](../backend/mall-trade/src/main/java/cn/shiguang/trade/CartSnapshot.java) 按商品类型、商品和 SKU 排序。确认值覆盖购物车行 ID、商品 ID、SKU、数量和单价。只有服务器重新计算的值匹配时才创建订单。它只用于变化检测，鉴权、金额、可售状态和归属仍由服务端校验。提交已成功但响应丢失时，相同请求可以在购物车清空后重放。地址 ID 对应的地址内容若被原地编辑，订单保存下单时的地址快照。

## 支付后退款时序

```mermaid
sequenceDiagram
    autonumber
    participant A as 管理员
    participant F as RefundService
    participant D as MySQL
    participant W as 微信渠道
    participant J as RefundCompensationJob
    A->>F: 同意退款或发起整单退款
    F->>D: 锁订单、核对支付金额，提交 REQUESTED 和原退款单号
    F->>D: 短事务领取到期任务，设置 next_check
    F->>W: 事务外按原单号请求退款
    alt 成功回调先到
        W-->>F: 已验签的退款通知
        F->>D: 锁订单，核对支付单，按退款号和在途状态写终态
        W-->>F: 迟到的 PROCESSING 应答
        F->>D: 条件更新影响零行，保留 SUCCESS
    else 渠道响应超时
        F-->>A: 返回已登记的 REQUESTED
        J->>F: 到期领取并核对原退款单
        F->>W: 先查询
        opt REQUESTED 且渠道明确查无此单
            F->>W: 用同一商户退款单号重提
        end
        F->>D: 短事务按当前状态写回
    end
```

- 普通微信退款与取消后迟到付款复用同一补偿入口。超时保留原单号，已受理的 `PROCESSING` 只查单。渠道返回 `ABNORMAL` 时保留在途状态并告警，核实前禁止换号。明确 `CLOSED` 后标记 `FAILED`。
- 余额退款在同一事务写余额、资金流水和退款结果。模拟微信退款走本地分支。未发货的 `PAID` 订单退回可售量一次，已发货商品需要验收。取消后迟到付款只处理资金，不再动库存。
- [并发测试](../backend/mall-trade/src/test/java/cn/shiguang/trade/TradeClosureTest.java) 用闩锁挂起渠道返回，在另一线程先完成回调，验证事务外调用和迟到响应保护。

## 核心表关系

```mermaid
erDiagram
    MEMBER ||--o{ MEMBER_ADDRESS : owns
    MEMBER ||--o{ CART_ITEM : selects
    MEMBER ||--o{ ORDER_MASTER : places
    MEMBER ||--o| MEMBER_BALANCE : holds
    MEMBER ||--o{ BALANCE_LOG : records
    PRODUCT ||--o{ CART_ITEM : references
    PRODUCT ||--o| BOOK_PRODUCT : book
    PRODUCT ||--o| CLOTHING_ITEM : garment
    BOOK_PRODUCT ||--o{ BOOK_SKU : grades
    PRODUCT ||--o{ ORDER_ITEM : snapshots
    ORDER_MASTER ||--|{ ORDER_ITEM : contains
    ORDER_ITEM ||--|| INVENTORY_RESERVATION : reserves
    ORDER_ITEM ||--o{ INVENTORY_EVENT : produces
    ORDER_MASTER ||--o| PAY_RECORD : payment
    ORDER_MASTER ||--o| REFUND_RECORD : refund
    PRODUCT o|--o{ CACHE_INVALIDATION_EVENT : invalidates
    ORDER_MASTER {
        bigint id PK
        varchar order_no UK
        bigint member_id FK
        varchar request_key
        char request_hash
        varchar status
    }
    BOOK_SKU {
        bigint sku_id PK
        bigint product_id FK
        int stock_qty
        int locked_qty
    }
    REFUND_RECORD {
        bigint order_id PK
        varchar refund_no UK
        varchar status
        datetime next_check
    }
```

图中包含业务关联，物理约束见 [Flyway 脚本](../backend/mall-boot/src/main/resources/db/migration)。订单以 `(member_id, request_key)` 联合唯一。库存事件通过来源类型、来源行和动作区分预留、消耗、释放与退回。缓存事件允许商品 ID 为空，表示目录级失效。

## 演示库核对

| 订单 | 订单状态 | 支付记录 | 退款记录 | 库存记录 |
| --- | --- | --- | --- | --- |
| #6，会员发起，12 元 | CANCELLED | SUCCESS | MEMBER / SUCCESS | RESERVE → CONSUME → RETURN |
| #2，取消后到账，17 元 | CANCELLED | SUCCESS | SYSTEM / SUCCESS | RESERVE → RELEASE |

同为已取消和已退款，库存动作不同。以下查询使用本地演示订单 ID，复现时替换为当前实例返回的 ID。

```sql
SELECT oi.order_id, e.action, e.available_delta, e.locked_delta
FROM order_item oi JOIN inventory_event e ON e.source_line_id = oi.id
WHERE oi.order_id IN (2, 6) AND e.source_type = 'ORDER'
ORDER BY oi.order_id, e.id;
```
