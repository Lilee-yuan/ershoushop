CREATE TABLE member (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    appid VARCHAR(64) NOT NULL,
    openid VARCHAR(128) NOT NULL,
    unionid VARCHAR(128),
    nickname VARCHAR(80),
    avatar VARCHAR(512),
    phone VARCHAR(24),
    member_level INT NOT NULL DEFAULT 1,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
    UNIQUE(appid,openid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE member_address (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    member_id BIGINT NOT NULL,
    recipient VARCHAR(60) NOT NULL,
    phone VARCHAR(24) NOT NULL,
    region VARCHAR(160) NOT NULL,
    detail VARCHAR(255) NOT NULL,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    default_owner BIGINT GENERATED ALWAYS AS (IF(is_default,member_id,NULL)) STORED UNIQUE,
    FOREIGN KEY(member_id) REFERENCES member(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE category (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    parent_id BIGINT,
    name VARCHAR(64) NOT NULL,
    category_code VARCHAR(64) NOT NULL UNIQUE,
    FOREIGN KEY(parent_id) REFERENCES category(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE product (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_code VARCHAR(64) NOT NULL UNIQUE,
    product_type VARCHAR(16) NOT NULL COMMENT 'BOOK/CLOTHING',
    title VARCHAR(160) NOT NULL,
    sub_title VARCHAR(255),
    category_id BIGINT NOT NULL,
    main_image VARCHAR(512),
    sale_price DECIMAL(10,2) NOT NULL CHECK(sale_price>=0),
    market_price DECIMAL(10,2),
    stock_mode VARCHAR(12) NOT NULL COMMENT 'QTY/UNIQUE',
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/ON_SALE/OFF_SHELF',
    source VARCHAR(12) NOT NULL COMMENT 'MANUAL/RECYCLE',
    CHECK((product_type='BOOK' AND stock_mode='QTY') OR (product_type='CLOTHING' AND stock_mode='UNIQUE')),
    FOREIGN KEY(category_id) REFERENCES category(id),
    UNIQUE(id,product_type),
    INDEX(status,category_id,sale_price)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE book_isbn_master (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    isbn CHAR(13) NOT NULL UNIQUE,
    title VARCHAR(200) NOT NULL,
    author VARCHAR(160),
    publisher VARCHAR(120),
    publish_month CHAR(7),
    edition VARCHAR(48),
    list_price DECIMAL(10,2),
    category_id BIGINT,
    intro TEXT,
    cover_url VARCHAR(512),
    source VARCHAR(32) NOT NULL,
    data_status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/VERIFIED',
    FOREIGN KEY(category_id) REFERENCES category(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE book_product (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL UNIQUE,
    product_type VARCHAR(16) NOT NULL DEFAULT 'BOOK' CHECK(product_type='BOOK'),
    isbn CHAR(13) NOT NULL UNIQUE,
    edition_note VARCHAR(255),
    UNIQUE(product_id,isbn),
    FOREIGN KEY(product_id,product_type) REFERENCES product(id,product_type),
    FOREIGN KEY(isbn) REFERENCES book_isbn_master(isbn)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE book_sku (
    sku_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL,
    isbn CHAR(13) NOT NULL,
    grade VARCHAR(16) NOT NULL COMMENT 'NEW/LIKE_NEW/GOOD/ACCEPTABLE',
    sale_price DECIMAL(10,2) NOT NULL CHECK(sale_price>=0),
    stock_qty INT NOT NULL DEFAULT 0 CHECK(stock_qty>=0),
    locked_qty INT NOT NULL DEFAULT 0 CHECK(locked_qty>=0),
    version BIGINT NOT NULL DEFAULT 0,
    CHECK(grade IN ('NEW','LIKE_NEW','GOOD','ACCEPTABLE')),
    UNIQUE(isbn,grade),
    UNIQUE(product_id,sku_id),
    FOREIGN KEY(product_id,isbn) REFERENCES book_product(product_id,isbn)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE clothing_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL UNIQUE,
    product_type VARCHAR(16) NOT NULL DEFAULT 'CLOTHING' CHECK(product_type='CLOTHING'),
    item_code VARCHAR(64) NOT NULL UNIQUE,
    kind VARCHAR(64),
    brand VARCHAR(80),
    color VARCHAR(32),
    material VARCHAR(128),
    size VARCHAR(32),
    grade VARCHAR(16) COMMENT 'NEW/LIKE_NEW/GOOD/ACCEPTABLE',
    images JSON,
    flaw_desc TEXT,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/IN_STOCK/LOCKED/SOLD/QUARANTINED',
    locked_order_item_id BIGINT UNIQUE,
    CHECK((status='LOCKED')=(locked_order_item_id IS NOT NULL)),
    UNIQUE(product_id,item_code),
    FOREIGN KEY(product_id,product_type) REFERENCES product(id,product_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE cart_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    member_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_type VARCHAR(16) NOT NULL COMMENT 'BOOK/CLOTHING',
    sku_id BIGINT,
    spec_key BIGINT GENERATED ALWAYS AS (COALESCE(sku_id,0)) STORED,
    quantity INT NOT NULL CHECK(quantity>0),
    selected BOOLEAN NOT NULL DEFAULT TRUE,
    CHECK((product_type='BOOK' AND sku_id IS NOT NULL) OR (product_type='CLOTHING' AND sku_id IS NULL AND quantity=1)),
    UNIQUE(member_id,product_id,spec_key),
    FOREIGN KEY(member_id) REFERENCES member(id),
    FOREIGN KEY(product_id,product_type) REFERENCES product(id,product_type),
    FOREIGN KEY(product_id,sku_id) REFERENCES book_sku(product_id,sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE order_master (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    order_no VARCHAR(64) NOT NULL UNIQUE,
    member_id BIGINT NOT NULL,
    request_key VARCHAR(64) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    goods_amount DECIMAL(10,2) NOT NULL,
    freight DECIMAL(10,2) NOT NULL DEFAULT 0,
    total_amount DECIMAL(10,2) NOT NULL,
    status VARCHAR(20) NOT NULL COMMENT 'CREATED/CLOSING/PAID/CANCELLED/SHIPPED/COMPLETED',
    address_snapshot JSON NOT NULL,
    expires_at DATETIME NOT NULL,
    UNIQUE(member_id,request_key),
    INDEX(status,expires_at),
    FOREIGN KEY(member_id) REFERENCES member(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE order_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    order_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_type VARCHAR(16) NOT NULL COMMENT 'BOOK/CLOTHING',
    sku_id BIGINT,
    item_code VARCHAR(64),
    title VARCHAR(160) NOT NULL,
    image VARCHAR(512),
    unit_price DECIMAL(10,2) NOT NULL,
    quantity INT NOT NULL CHECK(quantity>0),
    CHECK((product_type='BOOK' AND sku_id IS NOT NULL AND item_code IS NULL) OR (product_type='CLOTHING' AND sku_id IS NULL AND item_code IS NOT NULL AND quantity=1)),
    FOREIGN KEY(order_id) REFERENCES order_master(id),
    FOREIGN KEY(product_id,product_type) REFERENCES product(id,product_type),
    FOREIGN KEY(product_id,sku_id) REFERENCES book_sku(product_id,sku_id),
    FOREIGN KEY(product_id,item_code) REFERENCES clothing_item(product_id,item_code),
    UNIQUE(product_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE inventory_reservation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    order_item_id BIGINT NOT NULL UNIQUE,
    quantity INT NOT NULL CHECK(quantity>0),
    status VARCHAR(16) NOT NULL COMMENT 'RESERVED/CONSUMED/RELEASED' CHECK(status IN ('RESERVED','CONSUMED','RELEASED')),
    FOREIGN KEY(order_item_id) REFERENCES order_item(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE inventory_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL,
    sku_id BIGINT,
    source_type VARCHAR(32) NOT NULL,
    source_line_id BIGINT NOT NULL,
    action VARCHAR(32) NOT NULL COMMENT 'RECEIVE/RESERVE/CONSUME/RELEASE/RETURN',
    available_delta INT NOT NULL,
    locked_delta INT NOT NULL,
    UNIQUE(source_type,source_line_id,action),
    FOREIGN KEY(product_id) REFERENCES product(id),
    FOREIGN KEY(product_id,sku_id) REFERENCES book_sku(product_id,sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE pay_record (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    order_id BIGINT NOT NULL,
    pay_no VARCHAR(64) NOT NULL UNIQUE,
    channel VARCHAR(20) NOT NULL,
    amount DECIMAL(10,2) NOT NULL CHECK(amount>=0),
    status VARCHAR(20) NOT NULL COMMENT 'CREATED/PAYING/SUCCESS/CLOSED/UNKNOWN',
    transaction_no VARCHAR(96) UNIQUE,
    FOREIGN KEY(order_id) REFERENCES order_master(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE recycle_order (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    order_no VARCHAR(64) NOT NULL UNIQUE,
    member_id BIGINT NOT NULL,
    channel VARCHAR(12) NOT NULL COMMENT 'HOME/COURIER',
    status VARCHAR(32) NOT NULL COMMENT 'SUBMITTED/COLLECTED/QUALITY_CHECKING/PRICED/USER_CONFIRMED/SETTLED/USER_REJECTED/RETURNING/RETURNED',
    quote_version INT NOT NULL DEFAULT 0,
    FOREIGN KEY(member_id) REFERENCES member(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE recycle_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    recycle_order_id BIGINT NOT NULL,
    isbn CHAR(13),
    clothing_desc TEXT,
    grade VARCHAR(16),
    inspection_result VARCHAR(16) COMMENT 'PASS/REJECT',
    deal_price DECIMAL(10,2),
    FOREIGN KEY(recycle_order_id) REFERENCES recycle_order(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE recycle_price_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    category_id BIGINT NOT NULL,
    version INT NOT NULL,
    base_price DECIMAL(10,2) NOT NULL,
    grade_factors JSON NOT NULL,
    market_factor DECIMAL(10,4) NOT NULL,
    UNIQUE(category_id,version),
    FOREIGN KEY(category_id) REFERENCES category(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE ai_provider_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    provider VARCHAR(64) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    model VARCHAR(96) NOT NULL,
    key_ref VARCHAR(96) NOT NULL,
    input_rate DECIMAL(20,8) NOT NULL,
    output_rate DECIMAL(20,8) NOT NULL,
    currency CHAR(3) NOT NULL,
    UNIQUE(provider,model)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE prompt_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    name VARCHAR(96) NOT NULL,
    version INT NOT NULL,
    scene VARCHAR(64) NOT NULL,
    template TEXT NOT NULL,
    variables JSON NOT NULL,
    UNIQUE(scene,name,version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE ai_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    task_type VARCHAR(64) NOT NULL,
    source_key VARCHAR(128) NOT NULL,
    input_version INT NOT NULL,
    input_json JSON NOT NULL,
    output_json JSON,
    status VARCHAR(16) NOT NULL COMMENT 'PENDING/PROCESSING/SUCCESS/FAILED/REVIEW',
    retry_count INT NOT NULL DEFAULT 0,
    UNIQUE(task_type,source_key,input_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE ai_call_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    task_id BIGINT,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(96) NOT NULL,
    scene VARCHAR(64) NOT NULL,
    prompt_tokens INT,
    completion_tokens INT,
    cost DECIMAL(20,8),
    currency CHAR(3) NOT NULL,
    duration_ms INT NOT NULL,
    success BOOLEAN NOT NULL,
    error_message VARCHAR(512),
    FOREIGN KEY(task_id) REFERENCES ai_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE ai_review_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    task_id BIGINT NOT NULL,
    result VARCHAR(16) COMMENT 'PASS/REJECT/MODIFY',
    corrected_data JSON,
    reviewer_id BIGINT,
    FOREIGN KEY(task_id) REFERENCES ai_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE price_factor_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    business_date DATE NOT NULL,
    product_id BIGINT NOT NULL,
    sku_id BIGINT,
    stock_qty INT NOT NULL,
    age_days INT NOT NULL,
    sales_30d INT NOT NULL,
    sales_90d INT NOT NULL,
    market_price DECIMAL(10,2),
    recycle_cost DECIMAL(10,2),
    UNIQUE(business_date,product_id,(COALESCE(sku_id,0))),
    FOREIGN KEY(product_id) REFERENCES product(id),
    FOREIGN KEY(product_id,sku_id) REFERENCES book_sku(product_id,sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

CREATE TABLE price_change_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    product_id BIGINT NOT NULL,
    sku_id BIGINT,
    old_price DECIMAL(10,2) NOT NULL,
    new_price DECIMAL(10,2) NOT NULL,
    reason TEXT NOT NULL,
    trigger_type VARCHAR(16) NOT NULL COMMENT 'RULE/MODEL/MANUAL/AI',
    FOREIGN KEY(product_id) REFERENCES product(id),
    FOREIGN KEY(product_id,sku_id) REFERENCES book_sku(product_id,sku_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

ALTER TABLE clothing_item ADD FOREIGN KEY(product_id,locked_order_item_id)
    REFERENCES order_item(product_id,id);
