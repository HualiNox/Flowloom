-- 为已注册 Agent 表新增设备信息组合指纹字段
-- `fingerprint`: 由 hostname、tag、agent_version、os、arch 组合计算的 SHA-256 指纹（64 位小写十六进制），用于心跳比对设备信息变更
ALTER TABLE agent
    ADD COLUMN IF NOT EXISTS fingerprint VARCHAR(64);
