-- 阶段六 · 回收业务与遗留系统对接
-- 1) 会员虚拟余额（回收款入账）+ 流水审计
-- 2) recycle_item 补充字段（服装品类/品牌/图片、预估价、实际品相、书名回显）

-- 会员虚拟余额：每会员一行，version 乐观锁防并发入账
CREATE TABLE member_balance (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    member_id BIGINT NOT NULL UNIQUE,
    balance DECIMAL(12,2) NOT NULL DEFAULT 0 CHECK(balance>=0),
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY(member_id) REFERENCES member(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 余额流水审计：每次变动双写，禁止只改余额
CREATE TABLE balance_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    member_id BIGINT NOT NULL,
    change_type VARCHAR(24) NOT NULL COMMENT 'RECYCLE_SETTLE/REFUND/ADJUST',
    amount DECIMAL(12,2) NOT NULL,
    balance_after DECIMAL(12,2) NOT NULL,
    ref_id BIGINT,
    ref_no VARCHAR(64),
    remark VARCHAR(255),
    INDEX(member_id,created_at),
    FOREIGN KEY(member_id) REFERENCES member(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- recycle_item 补字段：服装属性、图片、预估价、实际品相、书名回显
ALTER TABLE recycle_item
    ADD COLUMN category_name VARCHAR(64) COMMENT '服装品类/图书分类名',
    ADD COLUMN brand VARCHAR(80) COMMENT '服装品牌',
    ADD COLUMN images JSON COMMENT '服装图片',
    ADD COLUMN self_grade VARCHAR(16) COMMENT '用户自评品相',
    ADD COLUMN actual_grade VARCHAR(16) COMMENT '质检实际品相',
    ADD COLUMN estimate_price DECIMAL(10,2) COMMENT '预估回收价',
    ADD COLUMN title VARCHAR(200) COMMENT '图书书名回显',
    ADD COLUMN author VARCHAR(160) COMMENT '图书作者回显',
    ADD COLUMN item_type VARCHAR(16) NOT NULL DEFAULT 'BOOK' COMMENT 'BOOK/CLOTHING';
