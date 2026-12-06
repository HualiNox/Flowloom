-- 为已注册 Agent 表新增设备信息组合指纹字段
ALTER TABLE agent
    ADD COLUMN fingerprint TEXT;
