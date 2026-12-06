package com.mewrix.flowloom.core.agent.ws

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.agent.dto.request.AgentSnapshotRequest

/**
 * Agent 通过加密 WebSocket 信道发送给 Core 的帧载荷。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class AgentWsClientFrame(
    val type: String,
    val id: String? = null,
    val fingerprint: String? = null,
    val snapshot: AgentSnapshotRequest? = null,
    val hostname: String? = null,
    val tag: String? = null,
    val agentVersion: String? = null,
    val os: String? = null,
    val arch: String? = null
)

/**
 * Core 通过加密 WebSocket 信道返回给 Agent 的响应帧载荷。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AgentWsServerFrame(
    val type: String,
    val id: String? = null,
    val ok: Boolean? = null,
    val code: String? = null,
    val data: Any? = null
)
