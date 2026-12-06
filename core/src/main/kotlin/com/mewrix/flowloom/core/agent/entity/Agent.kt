package com.mewrix.flowloom.core.agent.entity

import java.time.Instant

/**
 * 已注册 Agent 实体，对应 `agent` 表。
 *
 * @property id Agent 唯一标识（32 字节 Ed25519 公钥的 Base64URL 编码）
 * @property hostname 设备主机名
 * @property tag 设备标签
 * @property agentVersion Agent 软件版本号
 * @property os 操作系统标识（如 `linux`、`macos`、`windows`）
 * @property arch CPU 架构标识（如 `x86_64`、`aarch64`）
 * @property fingerprint 设备信息组合指纹（SHA-256 十六进制摘要）
 * @property defaultAgent 是否为未指定目标 Agent 时的默认执行设备
 * @property createdAt 首次完成注册时间
 * @property updatedAt 最近一次完成注册或更新设备信息的时间
 * @property lastHeartbeatAt 最近一次成功上报心跳的时间
 */
data class Agent(
    var id: String = "",
    var hostname: String? = null,
    var tag: String? = null,
    var agentVersion: String? = null,
    var os: String? = null,
    var arch: String? = null,
    var fingerprint: String? = null,
    var defaultAgent: Boolean = false,
    var createdAt: Instant? = null,
    var updatedAt: Instant? = null,
    var lastHeartbeatAt: Instant? = null
)
