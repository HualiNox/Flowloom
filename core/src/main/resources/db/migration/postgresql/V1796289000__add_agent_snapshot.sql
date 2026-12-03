-- Agent 运行态系统状态快照表（每次成功心跳覆盖更新最新一条快照）
-- `agent_id`: 主键及唯一索引，关联已注册 Agent（级联删除）
-- `cpu_usage_percent`: CPU 占用率百分比（0.0 ~ 100.0）
-- `memory_total_bytes`: 物理内存总量（字节）
-- `memory_used_bytes`: 已用物理内存（字节）
-- `disk_total_bytes`: 存储空间总量（字节）
-- `disk_used_bytes`: 已用存储空间（字节）
-- `process_count`: 当前系统进程数
-- `network_rx_bytes`: 累计入站网络流量（字节）
-- `network_tx_bytes`: 累计出站网络流量（字节）
-- `network_rx_rate_bps`: 采样窗口内入站速率（字节/秒）
-- `network_tx_rate_bps`: 采样窗口内出站速率（字节/秒）
-- `updated_at`: 快照最近更新时间
CREATE TABLE IF NOT EXISTS agent_snapshot (
    agent_id            VARCHAR(64)      PRIMARY KEY REFERENCES agent (id) ON DELETE CASCADE,
    cpu_usage_percent   DOUBLE PRECISION NOT NULL,
    memory_total_bytes  BIGINT           NOT NULL,
    memory_used_bytes   BIGINT           NOT NULL,
    disk_total_bytes    BIGINT           NOT NULL,
    disk_used_bytes     BIGINT           NOT NULL,
    process_count       INTEGER          NOT NULL,
    network_rx_bytes    BIGINT           NOT NULL,
    network_tx_bytes    BIGINT           NOT NULL,
    network_rx_rate_bps BIGINT           NOT NULL DEFAULT 0,
    network_tx_rate_bps BIGINT           NOT NULL DEFAULT 0,
    updated_at          TIMESTAMPTZ      NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 显式为 agent_id 建立唯一索引以加速快照点查与关联查询
CREATE UNIQUE INDEX IF NOT EXISTS idx_agent_snapshot_agent_id
    ON agent_snapshot (agent_id);
