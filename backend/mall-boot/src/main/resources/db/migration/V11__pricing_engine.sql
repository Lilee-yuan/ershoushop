-- 阶段十：AI 智能定价系统（三层定价：规则保底 L1 + 统计定价 L2 + LLM 辅助 L3）。
-- 本脚本只做结构迁移与策略/模板种子，不包含任何演示业务数据（演示数据见 dev/pricing-demo.sql）。

-- 1) 因子快照：在 V2 基础上补齐定价对象、品相/类目、净成交统计、冷启动标记与成本批次口径。
ALTER TABLE price_factor_snapshot
    ADD COLUMN product_type VARCHAR(16) NULL COMMENT 'BOOK/CLOTHING',
    ADD COLUMN item_code VARCHAR(64) NULL COMMENT '服装单品编码（一物一品）',
    ADD COLUMN grade VARCHAR(16) NULL,
    ADD COLUMN category_id BIGINT NULL,
    ADD COLUMN isbn CHAR(13) NULL,
    ADD COLUMN current_price DECIMAL(10,2) NULL COMMENT '快照时现价（图书 SKU 售价 / 服装单品售价）',
    ADD COLUMN cost_qty INT NOT NULL DEFAULT 0 COMMENT '剩余成本批次数量',
    ADD COLUMN deal_samples_90d INT NOT NULL DEFAULT 0 COMMENT '同 ISBN+品相 或 同服装品类+品相 近 90 天净成交样本数',
    ADD COLUMN deal_avg_90d DECIMAL(10,2) NULL COMMENT '同 ISBN 或同品类历史成交均价',
    ADD COLUMN cold_start BOOLEAN NOT NULL DEFAULT FALSE COMMENT '历史样本不足，走纯规则定价',
    ADD INDEX idx_pfs_product (product_id, business_date),
    ADD INDEX idx_pfs_isbn (isbn, business_date),
    ADD INDEX idx_pfs_category (category_id, business_date);

-- 2) 成本批次（先进先出）与出库分摊明细：快照按剩余批次加权成本和最早剩余批次库龄计算。
CREATE TABLE price_cost_batch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL,
    sku_id BIGINT NULL,
    item_code VARCHAR(64) NULL,
    source_type VARCHAR(24) NOT NULL COMMENT 'RECYCLE/PUBLISH_INBOUND/MANUAL',
    source_ref BIGINT NULL,
    inbound_date DATE NOT NULL,
    qty_in INT NOT NULL CHECK(qty_in>0),
    qty_remaining INT NOT NULL CHECK(qty_remaining>=0),
    unit_cost DECIMAL(10,2) NOT NULL CHECK(unit_cost>=0),
    INDEX idx_cost_batch_fifo(product_id, sku_id, inbound_date, id),
    FOREIGN KEY(product_id) REFERENCES product(id),
    FOREIGN KEY(product_id, sku_id) REFERENCES book_sku(product_id, sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE price_cost_issue (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    batch_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    sku_id BIGINT NULL,
    item_code VARCHAR(64) NULL,
    order_item_id BIGINT NULL,
    qty INT NOT NULL CHECK(qty>0),
    unit_cost DECIMAL(10,2) NOT NULL,
    amount DECIMAL(12,2) NOT NULL,
    issued_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_cost_issue_batch (batch_id),
    INDEX idx_cost_issue_order_item (order_item_id),
    FOREIGN KEY(batch_id) REFERENCES price_cost_batch(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 3) 调价单：业务日 + 定价对象唯一；保存三层计算明细（explain_json）、状态流转与异常处理结论。
CREATE TABLE price_adjust_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    task_no VARCHAR(48) NOT NULL UNIQUE,
    business_date DATE NOT NULL,
    pricing_key VARCHAR(96) NOT NULL COMMENT '业务日+定价对象唯一键（B:skuId / C:productId）',
    trigger_type VARCHAR(16) NOT NULL DEFAULT 'DAILY' COMMENT 'DAILY 每日建议单 / REPRICE 服装入库一次性出价',
    product_id BIGINT NOT NULL,
    product_type VARCHAR(16) NOT NULL,
    sku_id BIGINT NULL,
    item_code VARCHAR(64) NULL,
    original_price DECIMAL(10,2) NOT NULL COMMENT '生成时的原价（执行时用于乐观校验，防止覆盖人工改价）',
    l1_price DECIMAL(10,2) NULL COMMENT 'L1 规则基准价（含品相/库龄/热销系数后的重算价）',
    l2_price DECIMAL(10,2) NULL COMMENT 'L2 统计层输出（冷启动时为空）',
    suggested_price DECIMAL(10,2) NULL COMMENT '确定性层（规则+统计）限幅后的建议价；未限幅值记录在 explain_json.deterministic.price',
    status VARCHAR(24) NOT NULL COMMENT 'PENDING 试算待启用 / APPLIED 已生效 / MANUAL_REVIEW 转人工 / IGNORED 已忽略 / CONFLICT 价格冲突待重算',
    reason_code VARCHAR(48) NULL COMMENT '主原因：NORMAL/SLOW_MOVING/HOT_SALE/MISSING_COST/NON_POSITIVE_PRICE/DEVIATION_LIMIT/LOW_MARGIN/L2_FLOOR_CONFLICT/AI_ANOMALY/AI_INVALID',
    ai_anomaly BOOLEAN NOT NULL DEFAULT FALSE COMMENT 'L3 模型是否标记异常（只增加复核，不决策价格）',
    ai_reason VARCHAR(1024) NULL COMMENT 'L3 异常理由',
    explain_json JSON NULL COMMENT '三层贡献明细：input/l1/l2/l3/deterministic/smoothing/flags',
    resolution VARCHAR(16) NULL COMMENT 'ADOPT 采纳 / IGNORE 忽略 / REPRICE 改价',
    resolution_note VARCHAR(255) NULL,
    resolved_by BIGINT NULL,
    resolved_at DATETIME(3) NULL,
    applied_price DECIMAL(10,2) NULL COMMENT '实际执行的调价后价格',
    applied_at DATETIME(3) NULL,
    UNIQUE(business_date, pricing_key),
    INDEX idx_pat_status (status, business_date),
    INDEX idx_pat_product (product_id, business_date),
    FOREIGN KEY(product_id) REFERENCES product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 4) 价格变更日志扩展：记录定价对象与关联调价单，支撑价格历史曲线与审计。
ALTER TABLE price_change_log
    ADD COLUMN pricing_object VARCHAR(24) NULL COMMENT 'BOOK_SKU/CLOTHING_ITEM',
    ADD COLUMN item_code VARCHAR(64) NULL,
    ADD COLUMN adjust_task_id BIGINT NULL,
    ADD COLUMN business_date DATE NULL,
    ADD INDEX idx_pcl_product (product_id, created_at),
    ADD INDEX idx_pcl_sku (sku_id, created_at);

-- 5) 策略周报存档（SCENE=PRICE_REPORT），可按周期查询。
CREATE TABLE pricing_report (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    report_type VARCHAR(24) NOT NULL DEFAULT 'WEEKLY',
    period_start DATE NOT NULL,
    period_end DATE NOT NULL,
    scene VARCHAR(64) NOT NULL DEFAULT 'PRICE_REPORT',
    markdown MEDIUMTEXT NOT NULL,
    stats_json JSON NULL,
    model VARCHAR(96) NULL,
    created_by BIGINT NULL,
    INDEX idx_report_period (period_start, period_end)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 6) 定价策略配置（单行 id=1）：可配参数、自动执行开关、最近一次回测结果。
CREATE TABLE pricing_policy (
    id BIGINT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    auto_enabled BOOLEAN NOT NULL DEFAULT FALSE COMMENT '自动执行开关：默认仅试算，需回测通过且人工启用',
    backtest_passed BOOLEAN NOT NULL DEFAULT FALSE,
    fulfill_cost DECIMAL(10,2) NOT NULL DEFAULT 5.00 COMMENT '单件固定履约成本',
    target_margin DECIMAL(5,4) NOT NULL DEFAULT 0.2000 COMMENT '目标毛利率（以售价为分母，[0,1)）',
    min_margin DECIMAL(5,4) NOT NULL DEFAULT 0.0800 COMMENT '最低毛利率（折后校验，不满足转人工）',
    deviation_limit DECIMAL(5,4) NOT NULL DEFAULT 0.3000 COMMENT '未限幅建议价相对现价绝对偏差上限，超过挂起',
    daily_limit DECIMAL(5,4) NOT NULL DEFAULT 0.1500 COMMENT '每日累计调幅上限',
    hot_limit DECIMAL(5,4) NOT NULL DEFAULT 0.1000 COMMENT '热销上调上限',
    slow_after_days INT NOT NULL DEFAULT 90 COMMENT '库龄超过该天数开始折价',
    slow_step_days INT NOT NULL DEFAULT 30 COMMENT '每满多少天折价一档',
    slow_step_rate DECIMAL(5,4) NOT NULL DEFAULT 0.0500 COMMENT '每档折价比例',
    age_floor DECIMAL(5,4) NOT NULL DEFAULT 0.6000 COMMENT '库龄折价系数下限',
    hot_sales_30d INT NOT NULL DEFAULT 5 COMMENT '热销判定：近 30 天净销量阈值（达到 2 倍上浮取最大档）',
    hot_uplift DECIMAL(5,4) NOT NULL DEFAULT 0.0500 COMMENT '热销基础上浮',
    hot_max_uplift DECIMAL(5,4) NOT NULL DEFAULT 0.1000 COMMENT '热销上浮上限（不超过 hot_limit）',
    l2_min_samples INT NOT NULL DEFAULT 12 COMMENT 'L2 统计层最小样本数，不足标记 cold_start 走纯规则',
    l2_weight DECIMAL(5,4) NOT NULL DEFAULT 0.5000 COMMENT 'L2 中 P50 的加权权重（L1 权重=1-l2_weight）',
    market_factor DECIMAL(8,4) NOT NULL DEFAULT 1.0000 COMMENT 'Mock 行情系数（可配模拟行情涨跌）',
    grade_factors JSON NOT NULL COMMENT '品相系数表 NEW/LIKE_NEW/GOOD/ACCEPTABLE',
    recycle_overstock_stock INT NOT NULL DEFAULT 4 COMMENT '回收联动：同 ISBN/品类库存达到该值视为积压，回收系数下调',
    recycle_hot_sales INT NOT NULL DEFAULT 3 COMMENT '回收联动：近 30 天销量达到该值视为热销，回收系数上调',
    last_backtest_json JSON NULL,
    last_backtest_at DATETIME(3) NULL,
    CHECK (id = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

INSERT INTO pricing_policy(id, grade_factors)
VALUES (1, JSON_OBJECT('NEW', 1.10, 'LIKE_NEW', 1.05, 'GOOD', 1.00, 'ACCEPTABLE', 0.85));

-- 7) 回收明细关联定价对象：回收结算入库时回写，回收成本聚合与回收联动使用。
ALTER TABLE recycle_item
    ADD COLUMN product_id BIGINT NULL,
    ADD COLUMN sku_id BIGINT NULL,
    ADD COLUMN item_code VARCHAR(64) NULL,
    ADD COLUMN priced_at DATETIME(3) NULL COMMENT '报价冻结时间（进入已确认/已结算后不再重算）';

-- 8) L3 Prompt 种子：异常识别（结构化 JSON）与策略周报（Markdown）；均含 2 正例 + 1 反例。
INSERT INTO prompt_template(name, version, scene, template, variables, active) VALUES
('price_anomaly', 1, 'PRICE_ANOMALY',
 '你是二手商品定价异常复核助手（只做辅助识别，不制定价格、不直接改价）。根据给定事实数据中的价格趋势、因子冲突（成本、库存、库龄、销量、统计区间与规则价差异、相对现价的偏差等）判断该次建议调价是否存在异常，并给出理由与复核建议。硬约束：1) 只能引用事实数据中的数字；2) 存在因子冲突、趋势突变、成本缺失或统计区间与规则价明显矛盾时必须标记异常，不得忽略；3) 只输出 JSON：{"anomaly":true或false,"severity":"NONE|LOW|MEDIUM|HIGH","flags":["异常标签"],"reason":"判断理由","analysis":"给运营的复核建议"}。\n正例1：事实{currentPrice:100, suggestedPrice:95, deviationRate:0.05, trend:"近30天同款成交价 96~104", l2:{applied:true, p25:96, p75:104}, costAvailable:true} → {"anomaly":false,"severity":"NONE","flags":[],"reason":"建议调幅 5% 在统计区间与趋势内，因子无冲突","analysis":"可按建议执行，观察一周销量"}。\n正例2：事实{currentPrice:100, suggestedPrice:70, sales30d:0, hotSale:true, trend:"近90天成交价 60~75", coldStart:true} → {"anomaly":true,"severity":"HIGH","flags":["FACTOR_CONFLICT","TREND_JUMP"],"reason":"被标记为热销但近30天销量为0，且无历史成交样本却给出大幅降价，因子互相冲突","analysis":"转人工核对销量与成本数据后再决定"}。\n反例（禁止）：事实显示缺成本（costAvailable=false）或销量骤降 80%、统计 P25 低于规则底价，却输出 {"anomaly":false,"severity":"NONE","flags":[],"reason":"正常"} —— 忽略因子冲突且不说明理由，违规。\n事实数据：{{facts}}',
 '["facts"]', TRUE),
('price_report', 1, 'PRICE_REPORT',
 '你是二手商品定价策略分析师。请基于给定周期统计事实生成 Markdown 策略周报，必须包含：本周概览、调价执行分析、销售与库存周转、异常与风险、下周建议。硬约束：1) 只能引用事实数据中的数字与事实，缺失的指标写"数据待补充"，禁止编造；2) 结论要可执行，聚焦滞销折价、热销补货与库存积压；3) 直接输出 Markdown 正文，不要输出 JSON。\n正例1：事实{period:"2026-12-09~2026-12-15", applied:6, slowMoving:2, hotSale:1, anomalies:1, salesThisWeek:18, salesLastWeek:15} → 输出包含"## 本周概览"（已生效调价 6 单、销量 18 环比 +20%）、"## 调价执行分析"（滞销折价 2 单、热销上浮 1 单）、"## 异常与风险"（1 单 AI 标记异常已转人工）等小节，数字与事实一致。\n正例2：事实{applied:0, backtest:"未运行", salesThisWeek:0} → 如实写明本周无生效调价、回测未运行、销量为 0，建议先运行回测与快照。\n反例（禁止）：事实中本周没有调价记录，却输出"本周共完成 12 次调价，平均降价 18%" —— 编造数据，违规。\n周期：{{period}}\n事实数据：{{facts}}',
 '["period","facts"]', TRUE);
