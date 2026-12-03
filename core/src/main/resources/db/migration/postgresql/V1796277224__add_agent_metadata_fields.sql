-- 为已注册 Agent 表补充设备主机名、标签、软件版本、操作系统、CPU 架构等不变量字段及最近更新时间
-- `hostname`: 设备主机名
-- `tag`: 设备标签
-- `agent_version`: Agent 软件版本号
-- `os`: 操作系统标识（如 linux、macos、windows）
-- `arch`: CPU 架构标识（如 x86_64、aarch64）
-- `updated_at`: 最近一次注册或更新设备信息的时间
ALTER TABLE agent
    ADD COLUMN IF NOT EXISTS hostname      VARCHAR(255),
    ADD COLUMN IF NOT EXISTS tag           VARCHAR(128),
    ADD COLUMN IF NOT EXISTS agent_version VARCHAR(64),
    ADD COLUMN IF NOT EXISTS os            VARCHAR(64),
    ADD COLUMN IF NOT EXISTS arch          VARCHAR(64),
    ADD COLUMN IF NOT EXISTS updated_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;
