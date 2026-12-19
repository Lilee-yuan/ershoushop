-- 阶段十三：管理端商品管理（二手商品资料补齐、上下架、库存盘点、分类维护）

-- 1) 分类归属商品类型：根分类打标（图书根=BOOK、服装根=CLOTHING），子分类继承所在根。
--    管理端商品分类下拉、回收建草稿商品分类映射都据此判断，不再依赖写死的分类 id。
ALTER TABLE category ADD COLUMN product_type VARCHAR(16) NULL COMMENT '根分类所属商品类型 BOOK/CLOTHING（子分类继承根分类）';
UPDATE category SET product_type='BOOK' WHERE parent_id IS NULL AND name='图书' AND product_type IS NULL;
UPDATE category SET product_type='CLOTHING' WHERE parent_id IS NULL AND name='服装' AND product_type IS NULL;
UPDATE category SET product_type='BOOK' WHERE parent_id IS NULL AND category_code='demo-books' AND product_type IS NULL;
UPDATE category SET product_type='CLOTHING' WHERE parent_id IS NULL AND category_code='demo-clothes' AND product_type IS NULL;

-- 2) 图书库存盘点（人工调账）记录：可追溯到操作人、原因与前后库存；库存流水同步写 inventory_event。
CREATE TABLE stock_adjust_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL,
    sku_id BIGINT NOT NULL,
    delta INT NOT NULL,
    before_qty INT NOT NULL,
    after_qty INT NOT NULL,
    reason VARCHAR(200) NOT NULL,
    operator_id BIGINT NULL,
    INDEX idx_stock_adjust_product (product_id, created_at),
    FOREIGN KEY(product_id) REFERENCES product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 3) 回收结算即入库：回收服装结算时创建的单品此前误写为 PENDING（未入库），导致永远无法发布上架。
--    结算即已收货，历史已结算回收服装统一修正为在库 IN_STOCK；新结算代码同步调整。
UPDATE clothing_item SET status='IN_STOCK'
WHERE status='PENDING'
  AND product_id IN (SELECT id FROM product WHERE source='RECYCLE' AND inbound_status='CONFIRMED');
