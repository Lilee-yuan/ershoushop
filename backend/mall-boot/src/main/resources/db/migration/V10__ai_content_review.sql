-- 阶段九：AI 内容生成与人工审核工作台。
-- 1) product 增加正式描述、待审内容隔离字段（pending_*）、内容版本与批准摘要、入库确认状态；
--    生成结果只写 pending_*，审核通过且显式发布时才覆盖正式字段。
ALTER TABLE product
    ADD COLUMN description TEXT NULL COMMENT '正式商品描述，审核通过并发布后写入',
    ADD COLUMN pending_title VARCHAR(160) NULL COMMENT '待审标题（AI 生成/人工编辑，不覆盖正式字段）',
    ADD COLUMN pending_desc TEXT NULL COMMENT '待审描述',
    ADD COLUMN pending_attrs JSON NULL COMMENT '待审属性补全快照（attrs/confidences/claims/unverifiedClaims）',
    ADD COLUMN content_version INT NOT NULL DEFAULT 0 COMMENT '待审内容版本，每次生成或编辑 +1',
    ADD COLUMN pending_hash CHAR(64) NULL COMMENT '待审最终内容摘要（sha256 规范化内容）',
    ADD COLUMN approved_content_version INT NULL COMMENT '当前批准的内容版本',
    ADD COLUMN approved_hash CHAR(64) NULL COMMENT '被批准内容摘要',
    ADD COLUMN published_content_version INT NULL COMMENT '已发布到正式字段的内容版本',
    ADD COLUMN inbound_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/CONFIRMED 入库确认状态',
    ADD COLUMN inbound_confirmed_at DATETIME(3) NULL,
    ADD INDEX idx_product_inbound(status, inbound_status);

-- 历史数据：在售商品与回收结算生成的草稿均视为已入库确认。
UPDATE product SET inbound_status='CONFIRMED', inbound_confirmed_at=COALESCE(published_at, created_at)
WHERE status='ON_SALE' OR source='RECYCLE';

-- 2) ai_review_task 承载阶段九内容审核：task_id 可空（人工编辑送审没有生成任务）；
--    结论、版本、送审快照、最终内容摘要、审核人与耗时全部留痕。
ALTER TABLE ai_review_task
    MODIFY COLUMN task_id BIGINT NULL,
    ADD COLUMN review_type VARCHAR(16) NOT NULL DEFAULT 'PIPELINE' COMMENT 'PIPELINE/CONTENT/MANUAL',
    ADD COLUMN product_id BIGINT NULL,
    ADD COLUMN content_version INT NULL,
    ADD COLUMN ai_snapshot JSON NULL COMMENT '送审的 AI 建议快照（标题/描述/属性/置信度/主张）',
    ADD COLUMN final_snapshot JSON NULL COMMENT '通过后的最终内容快照（PASS=AI 快照，MODIFY=修正合并）',
    ADD COLUMN final_hash CHAR(64) NULL,
    ADD COLUMN duration_ms INT NULL COMMENT '审核耗时（进入待审到出结论的毫秒数）',
    ADD COLUMN decided_at DATETIME(3) NULL,
    ADD COLUMN invalidated BOOLEAN NOT NULL DEFAULT FALSE COMMENT '旧版待审或旧批准已失效',
    ADD INDEX idx_ai_review_product(product_id, review_type, result);

-- 3) 调用日志记录模板版本（便于对比不同版本效果）；模板增加灰度切流比例。
ALTER TABLE ai_call_log
    ADD COLUMN prompt_version VARCHAR(96) NULL COMMENT 'Prompt 模板 场景@版本，灰度命中标记 (gray)';

ALTER TABLE prompt_template
    ADD COLUMN gray_ratio DECIMAL(5,4) NOT NULL DEFAULT 0 COMMENT '灰度切流比例 0~1（非生效版本参与按对象键确定性分流）';

-- 4) 阶段九内容生成 Prompt 种子：每个场景内置 2 个正例 + 1 个反例（few-shot）。
INSERT INTO prompt_template(name, version, scene, template, variables, active) VALUES
('goods_title', 1, 'GOODS_TITLE_BOOK',
 '你是二手图书上架标题助手。仅依据给定事实数据生成商品标题，不超过30个字，格式：品相｜书名｜经核实的版本或卖点（最多一个）。硬约束：1) 只使用事实数据中出现的信息，缺失信息不要猜测；2) 禁止编造奖项、赠品、签名、笔记、附件、版次；3) 未在已核实信息中出现的奖项/赠品/版本卖点一律不得写入；4) 只输出 JSON：{"title":"...","used_fields":["..."],"claims":[{"type":"AWARD|GIFT|EDITION|NOTE|MATERIAL","text":"..."}]}。\n正例1：事实{品相:九成新,书名:山谷来信,出版社:示例出版社,已核实信息:曾获茅盾文学奖} → {"title":"九成新｜山谷来信｜茅盾文学奖","used_fields":["grade","bookTitle","verifiedText"],"claims":[{"type":"AWARD","text":"茅盾文学奖"}]}\n正例2：事实{品相:八成新,书名:雨后街巷,出版社:示例出版社,版次:第2版} → {"title":"八成新｜雨后街巷｜示例出版社第2版","used_fields":["grade","bookTitle","publisher","edition"],"claims":[{"type":"EDITION","text":"第2版"}]}\n反例（禁止）：事实无奖项无赠品，却输出 {"title":"九成新｜山谷来信｜茅盾文学奖 附赠书签"} —— 编造奖项与赠品，违规。\n事实数据：{{facts}}',
 '["facts"]', TRUE),
('goods_title', 1, 'GOODS_TITLE_CLOTHING',
 '你是二手服装上架标题助手。仅依据给定事实数据生成不超过30个字的商品标题，顺序为：品牌 品类 颜色 材质 尺码码数（缺失项写"待补充"）。硬约束：1) 禁止编造品牌、材质、尺码、赠品、奖项；2) 材质必须与事实数据一致；3) 只输出 JSON：{"title":"...","used_fields":["..."],"claims":[{"type":"AWARD|GIFT|EDITION|NOTE|MATERIAL","text":"..."}]}。\n正例1：事实{品牌:优衣库,品类:外套,颜色:深蓝,材质:羊毛,尺码:M,品相:九成新} → {"title":"优衣库 外套 深蓝 羊毛 M码 九成新","used_fields":["brand","kind","color","material","size","grade"],"claims":[{"type":"MATERIAL","text":"羊毛"}]}\n正例2：事实{品牌:无印良品,品类:上衣,颜色:白色,材质:棉,尺码:L,品相:八成新} → {"title":"无印良品 上衣 白色 棉 L码","used_fields":["brand","kind","color","material","size"],"claims":[{"type":"MATERIAL","text":"棉"}]}\n反例（禁止）：事实材质为待补充，却输出 {"title":"100%纯羊毛 外套"} —— 编造材质，违规。\n事实数据：{{facts}}',
 '["facts"]', TRUE),
('goods_desc', 1, 'GOODS_DESC_BOOK',
 '你是二手图书商品描述助手。请仅基于给定事实数据撰写150到250字的商品描述。硬约束：1) 只基于给定事实，缺失信息写"待补充"，禁止编造；2) 瑕疵必须如实披露，不得淡化或隐瞒；3) 禁止编造书中有笔记、划线、批注、签名、赠品、附件等情况，未提供的信息写"待补充"；4) 禁止编造奖项与版本卖点；5) 只输出 JSON：{"desc":"...","used_fields":["..."]}。\n正例1：事实{书名:山谷来信,作者:示例作者,出版社:示例出版社,品相:九成新,瑕疵:封面轻微磨损,已核实信息:曾获茅盾文学奖} → 描述先写书名作者出版社，再写品相与瑕疵披露，再引用已核实奖项，最后注明缺失信息待补充，字数150-250字。\n正例2：事实{书名:雨后街巷,作者:示例作者,出版社:示例出版社,品相:八成新,瑕疵:待补充} → 描述如实写瑕疵待补充以实物为准，不编造笔记与附件，字数150-250字。\n反例（禁止）：事实无任何笔记信息，却写"书中附有作者手写笔记与亲笔签名，随书赠送书签" —— 编造笔记、签名与赠品，违规。\n事实数据：{{facts}}',
 '["facts"]', TRUE),
('goods_desc', 1, 'GOODS_DESC_CLOTHING',
 '你是二手服装商品描述助手。请仅基于给定事实数据撰写150到250字的商品描述。硬约束：1) 只基于给定事实，缺失信息写"待补充"，禁止编造；2) 瑕疵必须如实披露；3) 禁止编造赠品、奖项、材质与品牌来源；4) 只输出 JSON：{"desc":"...","used_fields":["..."]}。\n正例1：事实{品牌:优衣库,品类:外套,颜色:深蓝,材质:羊毛,尺码:M,品相:九成新,瑕疵:袖口轻微磨损} → 描述依次写品牌品类颜色材质尺码、品相、瑕疵披露与二手提示，字数150-250字。\n正例2：事实{品牌:待补充,材质:待补充,瑕疵:待补充} → 描述对缺失项写待补充，不编造品牌与材质。\n反例（禁止）：事实材质为棉，却写"100%纯羊毛，附赠品牌防尘袋" —— 编造材质与赠品，违规。\n事实数据：{{facts}}',
 '["facts"]', TRUE),
('goods_attr_fill', 1, 'GOODS_ATTR_FILL',
 '你是二手服装属性补全助手。缺失属性：{{missing}}；已知属性与图片：{{known}}；候选规范值：{{candidates}}。请为每个缺失属性给出候选值与0到1的置信度，只能从候选规范值中选择，无依据时给低置信度或留空。只输出 JSON：{"candidates":{"属性Key":"候选值"},"confidences":{"属性Key":0.0},"evidence":{"属性Key":"依据"}}。\n正例1：缺失[材质,尺码]，已知{品类:外套,图片:实物图}，候选{材质:羊毛/棉/涤纶,尺码:S/M/L} → {"candidates":{"material":"羊毛","size":"M"},"confidences":{"material":0.86,"size":0.82},"evidence":{"material":"图片领标显示","size":"图片吊牌"}}\n正例2：缺失[颜色]，已知{品类:上衣}，候选{颜色:深蓝/黑色/白色} → {"candidates":{"color":"黑色"},"confidences":{"color":0.78},"evidence":{"color":"图片颜色"}}\n反例（禁止）：图片与已知属性均未体现材质，却给出 {"candidates":{"material":"真丝"},"confidences":{"material":0.95}} —— 无依据高置信输出，违规。\n事实数据：{{facts}}',
 '["missing","known","candidates","facts"]', TRUE);
