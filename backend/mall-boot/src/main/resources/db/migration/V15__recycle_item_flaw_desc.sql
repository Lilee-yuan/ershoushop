-- 阶段十二补强：管理端回收质检审核工作台
-- 质检时录入的瑕疵/差异说明需要落库并在用户端与管理端回显（此前 InspectBody.flawDesc 未持久化）。
ALTER TABLE recycle_item ADD COLUMN flaw_desc VARCHAR(500) COMMENT '质检瑕疵/差异说明';
