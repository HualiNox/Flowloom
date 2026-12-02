-- 已注册 Agent 表
-- `id`: 主键，Agent 的 32 字节 Ed25519 身份公钥（Base64URL 编码）
-- `created_at`: 首次完成注册的时间
CREATE TABLE IF NOT EXISTS agent (
    id         VARCHAR(64) PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
