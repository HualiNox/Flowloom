-- Agent 注册令牌表（SQLite 版）
-- `id`: 主键，UUID 文本（默认生成 UUIDv4）
-- `token`: 注册用临时 token，唯一，过期或使用后失效
-- `used`: 是否已使用（0/1）
-- `used_at`: 使用时间（Unix 毫秒时间戳）
-- `created_at`: 创建时间（Unix 毫秒时间戳）
-- `expired_at`: 过期时间（Unix 毫秒时间戳）
CREATE TABLE IF NOT EXISTS agent_registration (
    id         TEXT    PRIMARY KEY DEFAULT (
        lower(
            hex(randomblob(4)) || '-' ||
            hex(randomblob(2)) || '-4' ||
            substr(hex(randomblob(2)), 2) || '-' ||
            substr('89ab', (abs(random()) % 4) + 1, 1) ||
            substr(hex(randomblob(2)), 2) || '-' ||
            hex(randomblob(6))
        )
    ),
    token      TEXT    NOT NULL UNIQUE,
    used       INTEGER NOT NULL DEFAULT 0,
    used_at    INTEGER,
    created_at INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    expired_at INTEGER NOT NULL,
    CONSTRAINT chk_agent_registration_expired_after_created
        CHECK (expired_at > created_at)
);

-- 加速未使用的待注册 token 查询与过期清理
CREATE INDEX IF NOT EXISTS idx_agent_registration_pending_expired_at
    ON agent_registration (expired_at)
    WHERE used = 0;
