package com.mewrix.flowloom.core.agent.entity

import java.time.Instant

/**
 * Agent 运行态系统快照实体，对应 `agent_snapshot` 表（以 `agent_id` 作为主键与唯一索引）。
 *
 * @property agentId Agent 唯一标识（外键关联 `agent.id`）
 * @property cpuUsagePercent CPU 占用率百分比（0.0 ~ 100.0）
 * @property memoryTotalBytes 物理内存总量（字节）
 * @property memoryUsedBytes 已用物理内存（字节）
 * @property diskTotalBytes 存储空间总量（字节）
 * @property diskUsedBytes 已用存储空间（字节）
 * @property processCount 当前系统进程数
 * @property networkRxBytes 累计入站网络流量（字节）
 * @property networkTxBytes 累计出站网络流量（字节）
 * @property networkRxRateBps 采样窗口内入站速率（字节/秒）
 * @property networkTxRateBps 采样窗口内出站速率（字节/秒）
 * @property updatedAt 快照最近更新时间
 */
data class AgentSnapshot(
    var agentId: String = "",
    var cpuUsagePercent: Double = 0.0,
    var memoryTotalBytes: Long = 0,
    var memoryUsedBytes: Long = 0,
    var diskTotalBytes: Long = 0,
    var diskUsedBytes: Long = 0,
    var processCount: Int = 0,
    var networkRxBytes: Long = 0,
    var networkTxBytes: Long = 0,
    var networkRxRateBps: Long = 0,
    var networkTxRateBps: Long = 0,
    var updatedAt: Instant? = null
)
