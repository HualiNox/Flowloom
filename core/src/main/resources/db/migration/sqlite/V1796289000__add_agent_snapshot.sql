-- Agent 运行态系统状态快照表（SQLite 版，每次成功心跳覆盖更新最新一条快照）
-- `agent_id`: 主键及唯一索引，关联已注册 Agent（级联删除，需启用 PRAGMA foreign_keys = ON）
CREATE TABLE IF NOT EXISTS agent_snapshot (
    agent_id            TEXT    PRIMARY KEY REFERENCES agent (id) ON DELETE CASCADE,
    cpu_usage_percent   REAL    NOT NULL,
    memory_total_bytes  INTEGER NOT NULL,
    memory_used_bytes   INTEGER NOT NULL,
    disk_total_bytes    INTEGER NOT NULL,
    disk_used_bytes     INTEGER NOT NULL,
    process_count       INTEGER NOT NULL,
    network_rx_bytes    INTEGER NOT NULL,
    network_tx_bytes    INTEGER NOT NULL,
    network_rx_rate_bps INTEGER NOT NULL DEFAULT 0,
    network_tx_rate_bps INTEGER NOT NULL DEFAULT 0,
    updated_at          INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);

-- 显式为 agent_id 建立唯一索引以加速快照点查与关联查询
CREATE UNIQUE INDEX IF NOT EXISTS idx_agent_snapshot_agent_id
    ON agent_snapshot (agent_id);
