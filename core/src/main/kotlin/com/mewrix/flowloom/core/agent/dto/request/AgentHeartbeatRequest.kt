package com.mewrix.flowloom.core.agent.dto.request

/**
 * Agent 心跳请求体（由客户端使用 Ed25519 私钥对原始请求体字节流签名，放入 `X-Signature` 请求头）。
 *
 * @property fingerprint 客户端根据当前设备信息计算的 SHA-256 指纹（64 位十六进制摘要）
 * @property snapshot 客户端采集的当前系统运行态快照（CPU 占用、内存、存储、进程数、网络流量）
 */
data class AgentHeartbeatRequest(
    val fingerprint: String,
    val snapshot: AgentSnapshotRequest
)
