-- 阶段七：AI 基础设施（LLM 接入层）。
-- 供应商启用开关与模型能力、调用日志 mock 标记、Prompt 模板生效版本、AI 日预算。

ALTER TABLE ai_provider_config
    ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN capabilities JSON NULL;

ALTER TABLE ai_call_log
    ADD COLUMN mock BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE prompt_template
    ADD COLUMN active BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE ai_daily_budget (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    business_date DATE NOT NULL,
    currency CHAR(3) NOT NULL,
    amount DECIMAL(20,8) NOT NULL,
    reserved DECIMAL(20,8) NOT NULL DEFAULT 0,
    UNIQUE(business_date,currency)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs;
