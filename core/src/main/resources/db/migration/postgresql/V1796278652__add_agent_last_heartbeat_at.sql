-- 为已注册 Agent 表新增最近心跳时间字段
-- `last_heartbeat_at`: Agent 最近一次成功心跳上报时间
ALTER TABLE agent
    ADD COLUMN IF NOT EXISTS last_heartbeat_at TIMESTAMPTZ;
