package com.mewrix.flowloom.core.agent.dto.response

import com.fasterxml.jackson.annotation.JsonProperty
import java.time.Instant

/**
 * Agent 当前主连接传输形态。
 */
enum class AgentTransport {
    /** 已建立并维持加密 WebSocket 主通道 */
    WS,

    /** WS 未连接，当前由周期 HTTP 心跳兜底维持在线 */
    HTTP,

    /** 离线或已主动断开连接 */
    OFFLINE
}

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
 * @property isDefault 是否为未指定目标 Agent 时的默认执行设备
 * @property online 设备当前是否在线（WS 连接中或处于 HTTP 心跳容错窗口内）
 * @property transport 当前生效的通信传输方式（`WS` / `HTTP` / `OFFLINE`）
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
    @get:JsonProperty("isDefault")
    val isDefault: Boolean = false,
    val online: Boolean = false,
    val transport: AgentTransport = AgentTransport.OFFLINE,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
    val lastHeartbeatAt: Instant? = null,
    val snapshot: AgentSnapshotResponse? = null
)
