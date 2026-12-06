-- 工作流定义表（SQLite 版，持久化 TaskDefinition 及累计运行计数与输出变更快照）
CREATE TABLE IF NOT EXISTS workflow_definition (
    id                         TEXT    PRIMARY KEY,
    name                       TEXT    NOT NULL,
    script                     TEXT    NOT NULL,
    agent_id                   TEXT,
    agent_tags_json            TEXT    NOT NULL DEFAULT '[]',
    trigger_type               TEXT    NOT NULL,
    trigger_config_json        TEXT    NOT NULL DEFAULT '{}',
    overlap_policy             TEXT    NOT NULL,
    max_concurrent_runs        INTEGER,
    enabled                    INTEGER NOT NULL DEFAULT 1,
    limits_json                TEXT,
    default_bindings_json      TEXT    NOT NULL DEFAULT '{}',
    metadata_json              TEXT    NOT NULL DEFAULT '{}',
    next_run_number            INTEGER NOT NULL DEFAULT 0,
    total_runs                 INTEGER NOT NULL DEFAULT 0,
    succeeded_runs             INTEGER NOT NULL DEFAULT 0,
    failed_runs                INTEGER NOT NULL DEFAULT 0,
    cancelled_runs             INTEGER NOT NULL DEFAULT 0,
    skipped_runs               INTEGER NOT NULL DEFAULT 0,
    has_last_succeeded_output  INTEGER NOT NULL DEFAULT 0,
    last_succeeded_output_json TEXT,
    last_changed_output_json   TEXT,
    last_changed_at            INTEGER,
    created_at                 INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    updated_at                 INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);

CREATE INDEX IF NOT EXISTS idx_workflow_definition_updated_at
    ON workflow_definition (updated_at DESC);

-- 工作流单次执行记录表（SQLite 版，持久化 ExecutionRun 及步骤轨迹与摘要日志）
CREATE TABLE IF NOT EXISTS workflow_run (
    run_id                TEXT    PRIMARY KEY,
    task_id               TEXT    NOT NULL REFERENCES workflow_definition (id) ON DELETE CASCADE,
    run_number            INTEGER NOT NULL,
    message               TEXT,
    agent_id              TEXT,
    agent_hostname        TEXT,
    agent_tags_json       TEXT    NOT NULL DEFAULT '[]',
    trigger_source        TEXT    NOT NULL,
    status                TEXT    NOT NULL,
    started_at            INTEGER NOT NULL,
    finished_at           INTEGER,
    duration_ms           INTEGER,
    instructions_executed INTEGER,
    output_json           TEXT,
    output_changed        INTEGER NOT NULL DEFAULT 0,
    logs_json             TEXT    NOT NULL DEFAULT '[]',
    steps_json            TEXT    NOT NULL DEFAULT '[]',
    error_code            TEXT,
    error_message         TEXT,
    chain_depth           INTEGER NOT NULL DEFAULT 0,
    trigger_event_json    TEXT
);

CREATE INDEX IF NOT EXISTS idx_workflow_run_task_run_number
    ON workflow_run (task_id, run_number DESC);

CREATE INDEX IF NOT EXISTS idx_workflow_run_status
    ON workflow_run (status);

-- 工作流步骤级流式终端日志分片表（SQLite 版，按 (run_id, seq) 去重写入）
CREATE TABLE IF NOT EXISTS workflow_run_log (
    run_id     TEXT    NOT NULL REFERENCES workflow_run (run_id) ON DELETE CASCADE,
    seq        INTEGER NOT NULL,
    step_index INTEGER,
    stream     TEXT    NOT NULL,
    text       TEXT    NOT NULL,
    timestamp  INTEGER NOT NULL,
    PRIMARY KEY (run_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_workflow_run_log_run_step_seq
    ON workflow_run_log (run_id, step_index, seq);
