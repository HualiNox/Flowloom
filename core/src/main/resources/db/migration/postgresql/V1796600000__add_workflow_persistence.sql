-- 工作流定义表（持久化 TaskDefinition 及累计运行计数与输出变更快照）
CREATE TABLE IF NOT EXISTS workflow_definition (
    id                         VARCHAR(128) PRIMARY KEY,
    name                       VARCHAR(255) NOT NULL,
    script                     TEXT         NOT NULL,
    agent_id                   VARCHAR(64),
    agent_tags_json            TEXT         NOT NULL DEFAULT '[]',
    trigger_type               VARCHAR(32)  NOT NULL,
    trigger_config_json        TEXT         NOT NULL DEFAULT '{}',
    overlap_policy             VARCHAR(32)  NOT NULL,
    max_concurrent_runs        INTEGER,
    enabled                    BOOLEAN      NOT NULL DEFAULT TRUE,
    limits_json                TEXT,
    default_bindings_json      TEXT         NOT NULL DEFAULT '{}',
    metadata_json              TEXT         NOT NULL DEFAULT '{}',
    next_run_number            BIGINT       NOT NULL DEFAULT 0,
    total_runs                 BIGINT       NOT NULL DEFAULT 0,
    succeeded_runs             BIGINT       NOT NULL DEFAULT 0,
    failed_runs                BIGINT       NOT NULL DEFAULT 0,
    cancelled_runs             BIGINT       NOT NULL DEFAULT 0,
    skipped_runs               BIGINT       NOT NULL DEFAULT 0,
    has_last_succeeded_output  BOOLEAN      NOT NULL DEFAULT FALSE,
    last_succeeded_output_json TEXT,
    last_changed_output_json   TEXT,
    last_changed_at            TIMESTAMPTZ,
    created_at                 TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                 TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_workflow_definition_updated_at
    ON workflow_definition (updated_at DESC);

-- 工作流单次执行记录表（持久化 ExecutionRun 及步骤轨迹与摘要日志）
CREATE TABLE IF NOT EXISTS workflow_run (
    run_id                VARCHAR(64)  PRIMARY KEY,
    task_id               VARCHAR(128) NOT NULL REFERENCES workflow_definition (id) ON DELETE CASCADE,
    run_number            BIGINT       NOT NULL,
    message               TEXT,
    agent_id              VARCHAR(64),
    agent_hostname        VARCHAR(255),
    agent_tags_json       TEXT         NOT NULL DEFAULT '[]',
    trigger_source        VARCHAR(32)  NOT NULL,
    status                VARCHAR(32)  NOT NULL,
    started_at            TIMESTAMPTZ  NOT NULL,
    finished_at           TIMESTAMPTZ,
    duration_ms           BIGINT,
    instructions_executed BIGINT,
    output_json           TEXT,
    output_changed        BOOLEAN      NOT NULL DEFAULT FALSE,
    logs_json             TEXT         NOT NULL DEFAULT '[]',
    steps_json            TEXT         NOT NULL DEFAULT '[]',
    error_code            VARCHAR(64),
    error_message         TEXT,
    chain_depth           INTEGER      NOT NULL DEFAULT 0,
    trigger_event_json    TEXT
);

CREATE INDEX IF NOT EXISTS idx_workflow_run_task_run_number
    ON workflow_run (task_id, run_number DESC);

CREATE INDEX IF NOT EXISTS idx_workflow_run_status
    ON workflow_run (status);

-- 工作流步骤级流式终端日志分片表（按 (run_id, seq) 去重写入）
CREATE TABLE IF NOT EXISTS workflow_run_log (
    run_id     VARCHAR(64) NOT NULL REFERENCES workflow_run (run_id) ON DELETE CASCADE,
    seq        BIGINT      NOT NULL,
    step_index INTEGER,
    stream     VARCHAR(16) NOT NULL,
    text       TEXT        NOT NULL,
    timestamp  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (run_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_workflow_run_log_run_step_seq
    ON workflow_run_log (run_id, step_index, seq);
