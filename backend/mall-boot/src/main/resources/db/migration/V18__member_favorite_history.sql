-- 阶段十五：会员收藏与浏览足迹
-- 收藏：同一会员对同一商品仅一条，取消收藏直接删除；浏览足迹：同一会员同一商品保留一条，重复浏览累加次数并刷新时间。
CREATE TABLE member_favorite (
  member_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (member_id, product_id),
  KEY idx_favorite_product (product_id),
  CONSTRAINT fk_favorite_member FOREIGN KEY (member_id) REFERENCES member (id),
  CONSTRAINT fk_favorite_product FOREIGN KEY (product_id) REFERENCES product (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='会员商品收藏';

CREATE TABLE browse_history (
  member_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL,
  viewed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  view_count INT NOT NULL DEFAULT 1,
  PRIMARY KEY (member_id, product_id),
  KEY idx_history_member_time (member_id, viewed_at),
  KEY idx_history_product (product_id),
  CONSTRAINT fk_history_member FOREIGN KEY (member_id) REFERENCES member (id),
  CONSTRAINT fk_history_product FOREIGN KEY (product_id) REFERENCES product (id),
  CONSTRAINT history_view_count_chk CHECK (view_count > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='会员浏览足迹';
