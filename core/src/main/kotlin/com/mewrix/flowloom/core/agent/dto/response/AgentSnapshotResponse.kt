package com.mewrix.flowloom.core.agent.dto.response

import java.time.Instant

/**
 * Agent 最新系统状态快照响应数据。
 *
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
data class AgentSnapshotResponse(
    val cpuUsagePercent: Double,
    val memoryTotalBytes: Long,
    val memoryUsedBytes: Long,
    val diskTotalBytes: Long,
    val diskUsedBytes: Long,
    val processCount: Int,
    val networkRxBytes: Long,
    val networkTxBytes: Long,
    val networkRxRateBps: Long,
    val networkTxRateBps: Long,
    val updatedAt: Instant? = null
)
