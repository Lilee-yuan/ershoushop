-- 阶段十一：性能与可观测性结构迁移（仅新增，不改写 V1~V11 已执行脚本）。
-- 1) 缓存失效事件表：事务提交后失效详情/列表/首页缓存，失败或未处理的失效事件持久化并定时重试；
-- 2) 二级索引补齐：订单按 member+状态、管理端订单按状态+id（延迟关联/游标分页）、AI 调用日志按 scene+时间与时间（成本指标）、
--    调价单按 status+id、资金流水按 member+时间+id、调价日志按 product+sku+时间；
-- 3) 慢查询参数由部署配置/运维脚本设置（MySQL 8 的 long_query_time 为运行时变量，不放入 Flyway）。

CREATE TABLE cache_invalidation_event (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    product_id    BIGINT       NULL COMMENT '相关商品 ID；NULL 表示目录级失效',
    status        VARCHAR(12)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/DONE/FAILED/DEAD',
    attempts      INT          NOT NULL DEFAULT 0,
    last_error    VARCHAR(512) NULL,
    next_retry_at DATETIME(3)  NULL,
    created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_cie_retry (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='缓存失效待处理事件（提交后持久化，失败重试）';

-- 订单：会员+状态+id（会员订单列表状态筛选游标分页），状态+id（管理端延迟关联/状态筛选）
CREATE INDEX idx_order_member_status ON order_master (member_id, status, id);
CREATE INDEX idx_order_status_id ON order_master (status, id);

-- AI 调用日志：场景+时间（按场景统计成本），时间（当日累计成本指标）
CREATE INDEX idx_acl_scene_time ON ai_call_log (scene, created_at);
CREATE INDEX idx_acl_created ON ai_call_log (created_at);

-- 调价单：状态+id（延迟关联排序取主键）
CREATE INDEX idx_pat_status_id ON price_adjust_task (status, id);

-- 资金流水：会员+时间+id（游标分页覆盖索引；原有 member_id(member_id,created_at) 保留兼容）
CREATE INDEX idx_balance_member_time ON balance_log (member_id, created_at, id);

-- 调价日志：商品+SKU+时间（价格历史曲线按 SKU 过滤排序；原有 (product_id, created_at) 保留）
CREATE INDEX idx_pcl_product_sku_time ON price_change_log (product_id, sku_id, created_at);
