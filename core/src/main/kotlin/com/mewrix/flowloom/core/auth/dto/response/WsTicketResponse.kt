package com.mewrix.flowloom.core.auth.dto.response

/**
 * 一次性 WebSocket 握手票据响应载荷（用于浏览端无法附加 Authorization 头的终端连接）。
 */
data class WsTicketResponse(
    val ticket: String,
    val expiresInSeconds: Long
)
