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
    val reason: String? = null,
    // 远程工作流执行上报、实时终端日志与宿主 RPC 调用字段
    val runId: String? = null,
    val stepPhase: String? = null,
    val stepIndex: Int? = null,
    val stepName: String? = null,
    val stepStatus: String? = null,
    val attempts: Int? = null,
    val output: Any? = null,
    val errorMessage: String? = null,
    val stream: String? = null,
    val text: String? = null,
    val timestamp: String? = null,
    val target: String? = null,
    val method: String? = null,
    val args: List<Any?>? = null,
    val status: String? = null,
    val durationMs: Long? = null,
    val instructionsExecuted: Long? = null,
    val logs: List<Map<String, Any?>>? = null,
    val errorCode: String? = null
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
    val message: String? = null,
    val data: Any? = null,
    val sessionId: String? = null,
    val cols: Int? = null,
    val rows: Int? = null,
    val dataB64: String? = null,
    val reason: String? = null,
    // 远程工作流执行下发与取消字段
    val runId: String? = null,
    val taskId: String? = null,
    val script: String? = null,
    val prelude: String? = null,
    val sourceName: String? = null,
    val timeoutMs: Long? = null,
    val maxInstructions: Long? = null,
    val execution: Map<String, Any?>? = null,
    val params: Map<String, Any?>? = null,
    val bindings: Map<String, Any?>? = null,
    val env: Map<String, String>? = null,
    val enabledHosts: List<String>? = null
)
