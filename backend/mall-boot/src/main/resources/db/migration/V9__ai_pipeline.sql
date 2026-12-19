-- 阶段八：AI 商品数据处理管线（图书 / 服装）。
-- 1) ai_task 增加步骤明细、租约、版本与错误信息（复用 V2 的 ai_task / ai_review_task）
-- 2) 来源草稿映射（重跑复用业务对象，item_code 只分配一次）
-- 3) 服装类目属性字典 + 同义词映射（管理端可维护）
-- 4) Mock OCR 规则表（仅本地/联调可控返回条码文本、模拟失败）

ALTER TABLE ai_task
    ADD COLUMN steps_json JSON NULL COMMENT '每步执行明细（断点查看）',
    ADD COLUMN error_message VARCHAR(512) NULL,
    ADD COLUMN lease_owner VARCHAR(64) NULL COMMENT '当前领取执行者',
    ADD COLUMN lease_until DATETIME(3) NULL COMMENT '租约到期时间',
    ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '版本号，防旧执行者写回',
    ADD COLUMN started_at DATETIME(3) NULL,
    ADD COLUMN finished_at DATETIME(3) NULL,
    ADD INDEX idx_ai_task_claim(status, lease_until),
    ADD INDEX idx_ai_task_source(task_type, source_key, input_version);

-- 来源草稿映射：同一来源重跑复用 product / clothing_item；手工来源首次建档分配唯一编号。
CREATE TABLE ai_source_draft (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    task_type VARCHAR(64) NOT NULL,
    source_key VARCHAR(128) NOT NULL,
    product_id BIGINT NOT NULL,
    item_code VARCHAR(64) NULL,
    UNIQUE(task_type, source_key),
    FOREIGN KEY(product_id) REFERENCES product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 类目属性字典：颜色/材质/品类/尺码/风格的规范候选值。
CREATE TABLE category_attr_dict (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    category_scope VARCHAR(32) NOT NULL DEFAULT 'CLOTHING' COMMENT 'CLOTHING 或具体品类',
    attr_key VARCHAR(32) NOT NULL COMMENT 'kind/color/material/size/style',
    canonical_value VARCHAR(64) NOT NULL,
    sort_no INT NOT NULL DEFAULT 0,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE(attr_key, canonical_value)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- 同义词映射：LLM 原始输出 → 字典规范值（如 藏青 → 深蓝）。
CREATE TABLE attr_synonym (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    attr_key VARCHAR(32) NOT NULL,
    synonym VARCHAR(64) NOT NULL,
    canonical_value VARCHAR(64) NOT NULL,
    UNIQUE(attr_key, synonym)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- Mock OCR 规则：按图片 URL 精确匹配，可配置条码/文本块与模拟失败次数（fail_times 递减）。
CREATE TABLE ai_mock_ocr_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    image_url VARCHAR(512) NOT NULL,
    barcodes JSON NOT NULL,
    texts JSON NOT NULL,
    fail_times INT NOT NULL DEFAULT 0,
    UNIQUE(image_url)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;

-- Prompt 模板种子。
INSERT INTO prompt_template(name, version, scene, template, variables, active) VALUES
('classify', 1, 'CATEGORY_CLASSIFY',
 '你是二手图书分类助手。书名：{{title}}；作者：{{author}}；出版社：{{publisher}}；简介：{{intro}}。候选分类：{{candidates}}。请选择最匹配的分类，只返回 JSON：{"categoryId":"分类ID","confidence":0~1的小数}。',
 '["title","author","publisher","intro","candidates"]', TRUE),
('extract', 1, 'CLOTHING_ATTR_EXTRACT',
 '你是二手服装鉴定助手。请根据图片与补充描述提取商品属性，属性候选表：{{candidates}}。仅返回符合 JSON Schema 的 JSON，并给出每个字段 0~1 的置信度。图片：{{images}}；补充描述：{{text}}',
 '["candidates","images","text"]', TRUE);

-- 属性字典种子。
INSERT INTO category_attr_dict(category_scope, attr_key, canonical_value, sort_no) VALUES
('CLOTHING', 'kind', '外套', 1),
('CLOTHING', 'kind', '上衣', 2),
('CLOTHING', 'kind', '裤装', 3),
('CLOTHING', 'kind', '裙装', 4),
('CLOTHING', 'color', '深蓝', 1),
('CLOTHING', 'color', '黑色', 2),
('CLOTHING', 'color', '白色', 3),
('CLOTHING', 'color', '灰色', 4),
('CLOTHING', 'color', '棕色', 5),
('CLOTHING', 'color', '米色', 6),
('CLOTHING', 'color', '绿色', 7),
('CLOTHING', 'material', '羊毛', 1),
('CLOTHING', 'material', '棉', 2),
('CLOTHING', 'material', '涤纶', 3),
('CLOTHING', 'material', '亚麻', 4),
('CLOTHING', 'material', '牛仔', 5),
('CLOTHING', 'material', '真丝', 6),
('CLOTHING', 'size', 'S', 1),
('CLOTHING', 'size', 'M', 2),
('CLOTHING', 'size', 'L', 3),
('CLOTHING', 'size', 'XL', 4),
('CLOTHING', 'style', '通勤', 1),
('CLOTHING', 'style', '休闲', 2),
('CLOTHING', 'style', '复古', 3),
('CLOTHING', 'style', '运动', 4);

INSERT INTO attr_synonym(attr_key, synonym, canonical_value) VALUES
('color', '藏青', '深蓝'),
('color', '藏蓝色', '深蓝'),
('color', '黑', '黑色'),
('color', '白', '白色'),
('color', '灰', '灰色'),
('color', '棕', '棕色'),
('color', '米白', '米色'),
('material', '纯棉', '棉'),
('material', '棉质', '棉'),
('material', '全棉', '棉'),
('kind', '大衣', '外套'),
('kind', '风衣', '外套'),
('kind', '夹克', '外套'),
('kind', '衬衫', '上衣'),
('kind', 'T恤', '上衣'),
('kind', '毛衣', '上衣'),
('kind', '针织衫', '上衣'),
('style', '职场', '通勤'),
('style', '日常', '休闲');
