-- 已注册 Agent 表（SQLite 版）
-- `id`: 主键，Agent 的 32 字节 Ed25519 身份公钥（Base64URL 编码）
-- `created_at`: 首次完成注册的时间（Unix 毫秒时间戳）
CREATE TABLE IF NOT EXISTS agent (
    id         TEXT    PRIMARY KEY,
    created_at INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);
