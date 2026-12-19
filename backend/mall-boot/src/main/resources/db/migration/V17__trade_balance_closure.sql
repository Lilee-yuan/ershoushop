-- 阶段十四：真实上线可运营闭环（售后退款申请、退款审核信息、余额提现申请）
ALTER TABLE refund_record
  ADD COLUMN reason VARCHAR(200) COLLATE utf8mb4_0900_as_cs NULL COMMENT '退款原因/会员申请说明' AFTER amount,
  ADD COLUMN initiator VARCHAR(16) COLLATE utf8mb4_0900_as_cs NOT NULL DEFAULT 'ADMIN' COMMENT '发起方 ADMIN/MEMBER' AFTER reason,
  ADD COLUMN remark VARCHAR(255) COLLATE utf8mb4_0900_as_cs NULL COMMENT '处理备注/驳回原因' AFTER initiator;

CREATE TABLE withdraw_request (
  id BIGINT NOT NULL AUTO_INCREMENT,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  member_id BIGINT NOT NULL,
  withdraw_no VARCHAR(48) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '提现申请单号',
  amount DECIMAL(12,2) NOT NULL COMMENT '提现金额（元）',
  account_type VARCHAR(16) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '收款方式 WECHAT/ALIPAY/BANK',
  account_info VARCHAR(200) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '收款账号说明',
  status VARCHAR(16) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT 'REQUESTED/PAID/REJECTED',
  operator_id BIGINT NULL COMMENT '审核人（admin_account.id）',
  remark VARCHAR(255) COLLATE utf8mb4_0900_as_cs NULL COMMENT '打款备注/驳回原因',
  handled_at DATETIME(3) NULL COMMENT '处理时间',
  PRIMARY KEY (id),
  UNIQUE KEY uk_withdraw_no (withdraw_no),
  KEY idx_withdraw_member (member_id, id),
  KEY idx_withdraw_status (status, id),
  CONSTRAINT fk_withdraw_member FOREIGN KEY (member_id) REFERENCES member (id),
  CONSTRAINT fk_withdraw_operator FOREIGN KEY (operator_id) REFERENCES admin_account (id),
  CONSTRAINT withdraw_amount_chk CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='会员余额提现申请';
