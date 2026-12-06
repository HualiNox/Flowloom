-- 普通环境变量表（支持全局 GLOBAL 与工作流级 WORKFLOW 作用域）
CREATE TABLE IF NOT EXISTS workflow_variable (
    id          VARCHAR(64)  PRIMARY KEY,
    scope_type  VARCHAR(16)  NOT NULL,
    scope_id    VARCHAR(128) NOT NULL DEFAULT '',
    name        VARCHAR(128) NOT NULL,
    value       TEXT         NOT NULL DEFAULT '',
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_workflow_variable_scope_name
    ON workflow_variable (scope_type, scope_id, name);

CREATE INDEX IF NOT EXISTS idx_workflow_variable_scope
    ON workflow_variable (scope_type, scope_id);
