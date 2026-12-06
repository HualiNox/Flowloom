-- 为已注册 Agent 表补充设备主机名、标签、软件版本、操作系统、CPU 架构等字段及最近更新时间
ALTER TABLE agent
    ADD COLUMN hostname TEXT;

ALTER TABLE agent
    ADD COLUMN tag TEXT;

ALTER TABLE agent
    ADD COLUMN agent_version TEXT;

ALTER TABLE agent
    ADD COLUMN os TEXT;

ALTER TABLE agent
    ADD COLUMN arch TEXT;

ALTER TABLE agent
    ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0;
