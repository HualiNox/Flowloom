-- 普通环境变量表（SQLite 版，支持全局 GLOBAL 与工作流级 WORKFLOW 作用域）
CREATE TABLE IF NOT EXISTS workflow_variable (
    id          TEXT    PRIMARY KEY,
    scope_type  TEXT    NOT NULL,
    scope_id    TEXT    NOT NULL DEFAULT '',
    name        TEXT    NOT NULL,
    value       TEXT    NOT NULL DEFAULT '',
    description TEXT,
    created_at  INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    updated_at  INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_workflow_variable_scope_name
    ON workflow_variable (scope_type, scope_id, name);

CREATE INDEX IF NOT EXISTS idx_workflow_variable_scope
    ON workflow_variable (scope_type, scope_id);
