-- 为已注册 Agent 表新增默认执行设备标记字段，并通过部分唯一索引保证全局最多存在一台默认执行 Agent
-- `is_default`: 是否作为未指定目标 Agent 时的默认执行设备
ALTER TABLE agent
    ADD COLUMN IF NOT EXISTS is_default BOOLEAN NOT NULL DEFAULT FALSE;

CREATE UNIQUE INDEX IF NOT EXISTS uq_agent_default_execution
    ON agent (is_default)
    WHERE is_default = TRUE;
