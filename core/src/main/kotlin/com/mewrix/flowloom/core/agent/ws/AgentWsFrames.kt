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
    val arch: String? = null,
    val sessionId: String? = null,
    val ok: Boolean? = null,
    val code: String? = null,
    val message: String? = null,
    val dataB64: String? = null,
    val exitCode: Int? = null,
    val reason: String? = null
)

/**
 * Core 通过加密 WebSocket 信道下发给 Agent 的帧载荷。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AgentWsServerFrame(
    val type: String,
    val id: String? = null,
    val ok: Boolean? = null,
    val code: String? = null,
    val data: Any? = null,
    val sessionId: String? = null,
    val cols: Int? = null,
    val rows: Int? = null,
    val dataB64: String? = null,
    val reason: String? = null
)
