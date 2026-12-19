# V2 数据模型

统一商品承担分类、上下架与列表展示。图书用规范化 ISBN-13 复用书目数据，品相决定实际售价与库存。每件服装具有独立瑕疵与唯一编码，只能锁定给一条订单行。商品类型通过组合外键与扩展保持一致。草稿可以尚无扩展，发布前仍需业务服务检查完整性。

```mermaid
erDiagram
    member {
        BIGINT id PK
        VARCHAR status
    }
    member_address {
        BIGINT id PK
    }
    category {
        BIGINT id PK
    }
    product {
        BIGINT id PK
        VARCHAR product_type
        VARCHAR status
    }
    book_isbn_master {
        BIGINT id PK
        CHAR isbn
    }
    book_product {
        BIGINT id PK
        VARCHAR product_type
        CHAR isbn
    }
    book_sku {
        BIGINT sku_id PK
        CHAR isbn
        VARCHAR grade
        INT stock_qty
        INT locked_qty
    }
    clothing_item {
        BIGINT id PK
        VARCHAR product_type
        VARCHAR item_code
        VARCHAR grade
        VARCHAR status
    }
    cart_item {
        BIGINT id PK
        VARCHAR product_type
    }
    order_master {
        BIGINT id PK
        VARCHAR status
    }
    order_item {
        BIGINT id PK
        VARCHAR product_type
        VARCHAR item_code
    }
    inventory_reservation {
        BIGINT id PK
        VARCHAR status
    }
    inventory_event {
        BIGINT id PK
    }
    pay_record {
        BIGINT id PK
        VARCHAR status
    }
    recycle_order {
        BIGINT id PK
        VARCHAR status
    }
    recycle_item {
        BIGINT id PK
        CHAR isbn
        VARCHAR grade
    }
    recycle_price_rule {
        BIGINT id PK
    }
    ai_provider_config {
        BIGINT id PK
    }
    prompt_template {
        BIGINT id PK
    }
    ai_task {
        BIGINT id PK
        VARCHAR status
    }
    ai_call_log {
        BIGINT id PK
    }
    ai_review_task {
        BIGINT id PK
    }
    price_factor_snapshot {
        BIGINT id PK
        INT stock_qty
    }
    price_change_log {
        BIGINT id PK
    }
    member ||--o{ member_address : "member_id"
    category |o--o{ category : "parent_id"
    category ||--o{ product : "category_id"
    category |o--o{ book_isbn_master : "category_id"
    product ||--o| book_product : "product_id,product_type"
    book_isbn_master ||--o| book_product : "isbn"
    book_product ||--o{ book_sku : "product_id,isbn"
    product ||--o| clothing_item : "product_id,product_type"
    member ||--o{ cart_item : "member_id"
    product ||--o{ cart_item : "product_id,product_type"
    book_sku |o--o{ cart_item : "product_id,sku_id"
    member ||--o{ order_master : "member_id"
    order_master ||--o{ order_item : "order_id"
    product ||--o{ order_item : "product_id,product_type"
    book_sku |o--o{ order_item : "product_id,sku_id"
    clothing_item |o--o{ order_item : "product_id,item_code"
    order_item ||--o| inventory_reservation : "order_item_id"
    product ||--o{ inventory_event : "product_id"
    book_sku |o--o{ inventory_event : "product_id,sku_id"
    order_master ||--o{ pay_record : "order_id"
    member ||--o{ recycle_order : "member_id"
    recycle_order ||--o{ recycle_item : "recycle_order_id"
    category ||--o{ recycle_price_rule : "category_id"
    ai_task |o--o{ ai_call_log : "task_id"
    ai_task ||--o{ ai_review_task : "task_id"
    product ||--o{ price_factor_snapshot : "product_id"
    book_sku |o--o{ price_factor_snapshot : "product_id,sku_id"
    product ||--o{ price_change_log : "product_id"
    book_sku |o--o{ price_change_log : "product_id,sku_id"
    order_item |o--o| clothing_item : "locked_order_item_id"
```

| 表 | 用途 | 业务字段 |
|---|---|---|
| member | 会员 | appid、openid、unionid、nickname、avatar、phone、member_level、status |
| member_address | 收货地址 | member_id、recipient、phone、region、detail、is_default、default_owner |
| category | 分类树 | parent_id、name、category_code |
| product | 统一商品 | product_code、product_type、title、sub_title、category_id、main_image、sale_price、market_price、stock_mode、status、source |
| book_isbn_master | ISBN主数据 | isbn、title、author、publisher、publish_month、edition、list_price、category_id、intro、cover_url、source、data_status |
| book_product | 图书扩展 | product_id、product_type、isbn、edition_note |
| book_sku | 品相库存 | product_id、isbn、grade、sale_price、stock_qty、locked_qty、version |
| clothing_item | 服装单件 | product_id、product_type、item_code、kind、brand、color、material、size、grade、images、flaw_desc、status、locked_order_item_id |
| cart_item | 购物车 | member_id、product_id、product_type、sku_id、spec_key、quantity、selected |
| order_master | 订单 | order_no、member_id、request_key、request_hash、goods_amount、freight、total_amount、status、address_snapshot、expires_at |
| order_item | 订单行 | order_id、product_id、product_type、sku_id、item_code、title、image、unit_price、quantity |
| inventory_reservation | 库存预留 | order_item_id、quantity、status |
| inventory_event | 库存流水 | product_id、sku_id、source_type、source_line_id、action、available_delta、locked_delta |
| pay_record | 支付记录 | order_id、pay_no、channel、amount、status、transaction_no |
| recycle_order | 回收单 | order_no、member_id、channel、status、quote_version |
| recycle_item | 回收明细 | recycle_order_id、isbn、clothing_desc、grade、inspection_result、deal_price |
| recycle_price_rule | 回收规则 | category_id、version、base_price、grade_factors、market_factor |
| ai_provider_config | 模型配置 | provider、base_url、model、key_ref、input_rate、output_rate、currency |
| prompt_template | 提示模板 | name、version、scene、template、variables |
| ai_task | 异步任务 | task_type、source_key、input_version、input_json、output_json、status、retry_count |
| ai_call_log | 调用日志 | task_id、provider、model、scene、prompt_tokens、completion_tokens、cost、currency、duration_ms、success、error_message |
| ai_review_task | 人工审核 | task_id、result、corrected_data、reviewer_id |
| price_factor_snapshot | 定价快照 | business_date、product_id、sku_id、stock_qty、age_days、sales_30d、sales_90d、market_price、recycle_cost |
| price_change_log | 调价日志 | product_id、sku_id、old_price、new_price、reason、trigger_type |

## 服务层约定

- 每表有创建和更新时间。ID 经接口输出为字符串。订单金额使用两位小数，AI 使用八位小数和币种。V2 预留后续领域表，未实现的字段随新迁移扩展。
- stock_qty 只统计可售数量。预留从可售转到 locked_qty，付款只减锁定数量，取消则转回可售。预留由订单行唯一标识。库存事件按来源、来源行、动作去重。流水只追加。
- 图书展示价取筛选后有库存的最低 SKU 价格，结算必须读取具体 SKU。售罄由库存派生，人工下架不自动恢复。
- 订单行保存商品快照。购物车以非空规格键去重。状态迁移、报价确认、结算责任、审核版本和库存流水写入留给后续业务阶段。
- 演示数据为虚构书目和服装，ISBN 仅用于测试，不代表真实书名。演示初始化直接写入起始库存，不模拟回收或支付。

## V4 · 管理身份和停用记录

V3 保留未使用。V4 在 member 增加 auth_version，状态改变后旧令牌失效。admin_account 独立存放员工身份、密码哈希、角色、启用和开发账号标记。member_status_log 记录操作员、会员、目标状态及时间，和状态更新在同一事务内提交。当前共 26 张业务表。

```mermaid
erDiagram
  admin_account ||--o{ member_status_log : admin_id
  member ||--o{ member_status_log : member_id
```
