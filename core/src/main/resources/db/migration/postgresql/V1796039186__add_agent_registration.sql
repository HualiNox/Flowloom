-- Agent 注册令牌表
-- `id`: 主键，UUID
-- `token`: 注册用临时 token，唯一，过期或使用后失效
-- `used`: 是否已使用
-- `used_at`: 使用时间
-- `created_at`: 创建时间
-- `expired_at`: 过期时间
CREATE TABLE IF NOT EXISTS agent_registration (
    id         UUID         PRIMARY KEY DEFAULT GEN_RANDOM_UUID(),
    token      VARCHAR(128) NOT NULL UNIQUE,
    used       BOOLEAN      NOT NULL DEFAULT FALSE,
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expired_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT chk_agent_registration_expired_after_created
        CHECK (expired_at > created_at)
);

-- 加速未使用的待注册 token 查询与过期清理
CREATE INDEX IF NOT EXISTS idx_agent_registration_pending_expired_at
    ON agent_registration (expired_at)
    WHERE NOT used;
