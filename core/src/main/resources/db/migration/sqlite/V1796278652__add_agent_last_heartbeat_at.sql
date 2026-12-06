-- 为已注册 Agent 表新增最近心跳时间字段（Unix 毫秒时间戳）
ALTER TABLE agent
    ADD COLUMN last_heartbeat_at INTEGER;
