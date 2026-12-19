-- 图书品相自查/质检清单：记录用户逐项自查与管理端逐项质检的答案及得分，便于复核与客诉溯源。
ALTER TABLE recycle_item
    ADD COLUMN self_condition VARCHAR(600) NULL COMMENT '图书自评品相清单 JSON',
    ADD COLUMN self_condition_score INT NULL COMMENT '图书自评品相得分',
    ADD COLUMN qc_condition VARCHAR(600) NULL COMMENT '质检品相清单 JSON',
    ADD COLUMN qc_condition_score INT NULL COMMENT '质检品相得分';
