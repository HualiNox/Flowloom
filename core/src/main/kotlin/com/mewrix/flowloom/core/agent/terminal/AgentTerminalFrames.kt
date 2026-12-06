package com.mewrix.flowloom.core.agent.terminal

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude

/**
 * 浏览器管理员终端 WebSocket 客户端上行帧。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class TerminalClientFrame(
    val type: String,
    val dataB64: String? = null,
    val cols: Int? = null,
    val rows: Int? = null
)

/**
 * 浏览器管理员终端 WebSocket 服务端下行帧。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TerminalServerFrame(
    val type: String,
    val sessionId: String? = null,
    val dataB64: String? = null,
    val code: String? = null,
    val message: String? = null,
    val exitCode: Int? = null,
    val reason: String? = null
)
