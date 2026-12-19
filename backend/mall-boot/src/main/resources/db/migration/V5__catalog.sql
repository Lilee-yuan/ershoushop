ALTER TABLE product
    ADD COLUMN published_at DATETIME(3) NULL,
    ADD COLUMN sales_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    ADD COLUMN deleted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD INDEX idx_catalog_new (status,deleted,published_at,id),
    ADD INDEX idx_catalog_hot (status,deleted,category_id,sales_count,id),
    ADD FULLTEXT INDEX ft_product_title (title,sub_title) WITH PARSER ngram;
UPDATE product SET published_at=created_at WHERE status='ON_SALE';

-- 只保存去元数据后的图片，不暴露磁盘路径。发布关系单独授权。
CREATE TABLE image_asset (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    resource_id CHAR(36) NOT NULL UNIQUE,
    owner_id BIGINT NOT NULL,
    owner_type VARCHAR(10) NOT NULL CHECK(owner_type IN ('MEMBER','STAFF')),
    content MEDIUMBLOB NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
);
CREATE TABLE product_image (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    product_id BIGINT NOT NULL,
    position_no INT NOT NULL CHECK(position_no BETWEEN 0 AND 8),
    asset_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    FOREIGN KEY(product_id) REFERENCES product(id),
    FOREIGN KEY(asset_id) REFERENCES image_asset(id),
    UNIQUE(product_id,position_no)
);
