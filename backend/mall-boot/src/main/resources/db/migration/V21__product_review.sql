-- 阶段十六：评价晒单
-- 一单一评：确认收货（COMPLETED）后可对订单整体评价一次；match_level 三档相符度回哺 AI 定价成色系数。
CREATE TABLE product_review (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  order_id BIGINT NOT NULL UNIQUE COMMENT '一单一评',
  member_id BIGINT NOT NULL,
  product_id BIGINT NOT NULL COMMENT '订单主商品（取首个订单行）',
  rating TINYINT NOT NULL CHECK (rating BETWEEN 1 AND 5),
  content VARCHAR(500) NOT NULL,
  images JSON COMMENT '实拍图路径数组，如 ["/api/file/xxx"]',
  match_level VARCHAR(16) NOT NULL COMMENT 'MATCH 相符 / GOOD 超出预期 / MISMATCH 与描述不符',
  KEY idx_review_product (product_id, id),
  KEY idx_review_member (member_id),
  CONSTRAINT fk_review_order FOREIGN KEY (order_id) REFERENCES order_master (id),
  CONSTRAINT fk_review_member FOREIGN KEY (member_id) REFERENCES member (id),
  CONSTRAINT fk_review_product FOREIGN KEY (product_id) REFERENCES product (id),
  CONSTRAINT review_match_level_chk CHECK (match_level IN ('MATCH', 'GOOD', 'MISMATCH'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='订单评价晒单';
