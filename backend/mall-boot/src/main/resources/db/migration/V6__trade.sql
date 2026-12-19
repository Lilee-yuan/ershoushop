ALTER TABLE order_master
    ADD shipped_by BIGINT,
    ADD shipped_at DATETIME,
    ADD tracking_no VARCHAR(80),
    ADD INDEX ix_member_orders(member_id,id),
    ADD FOREIGN KEY(shipped_by) REFERENCES admin_account(id);
ALTER TABLE order_item ADD grade VARCHAR(16);
ALTER TABLE pay_record
    ADD UNIQUE KEY uk_payment_order(order_id),
    ADD prepay_id VARCHAR(128),
    ADD next_check DATETIME(3),
    ADD INDEX ix_check(next_check);
CREATE TABLE refund_record (
    order_id BIGINT PRIMARY KEY,
    refund_no VARCHAR(32) NOT NULL UNIQUE,
    operator_id BIGINT,
    status VARCHAR(16) NOT NULL,
    amount DECIMAL(10,2) NOT NULL,
    next_check DATETIME(3),
    created_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    FOREIGN KEY(order_id) REFERENCES order_master(id),
    FOREIGN KEY(operator_id) REFERENCES admin_account(id),
    INDEX ix_refund_check(next_check)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE mock_payment (
    pay_no VARCHAR(64) PRIMARY KEY,
    due_at DATETIME(3) NOT NULL,
    status VARCHAR(16) NOT NULL,
    refunded BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB;
