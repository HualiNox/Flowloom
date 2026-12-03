package com.mewrix.flowloom.core.agent.dto.response

import java.time.Instant

/**
 * 已注册 Agent 设备概要与详情响应数据。
 *
 * @property id Agent 唯一标识（32 字节 Ed25519 公钥的 Base64URL 编码）
 * @property hostname 设备主机名
 * @property tag 设备标签
 * @property agentVersion Agent 软件版本号
 * @property os 操作系统标识
 * @property arch CPU 架构标识
 * @property fingerprint 设备信息组合指纹（SHA-256 十六进制摘要）
 * @property createdAt 首次完成注册时间
 * @property updatedAt 最近一次完成注册或更新设备信息的时间
 * @property lastHeartbeatAt 最近一次成功上报心跳的时间
 * @property snapshot 最近一次心跳携带的系统运行态快照
 */
data class AgentResponse(
    val id: String,
    val hostname: String? = null,
    val tag: String? = null,
    val agentVersion: String? = null,
    val os: String? = null,
    val arch: String? = null,
    val fingerprint: String? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val lastHeartbeatAt: Instant? = null,
    val snapshot: AgentSnapshotResponse? = null
)
