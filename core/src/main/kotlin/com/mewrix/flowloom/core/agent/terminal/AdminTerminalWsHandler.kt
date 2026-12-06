package com.mewrix.flowloom.core.agent.terminal

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PongMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.TextWebSocketHandler
import tools.jackson.databind.ObjectMapper

/**
 * 浏览器管理端远程终端 WebSocket 处理器。
 */
@Component
class AdminTerminalWsHandler(
    private val relayService: AgentTerminalRelayService,
    private val objectMapper: ObjectMapper
) : TextWebSocketHandler() {

    private val log = LoggerFactory.getLogger(AdminTerminalWsHandler::class.java)

    override fun afterConnectionEstablished(session: WebSocketSession) {
        val agentId = session.attributes[AdminTerminalWsHandshakeInterceptor.ATTR_AGENT_ID] as? String
        val adminSessionId = session.attributes[AdminTerminalWsHandshakeInterceptor.ATTR_ADMIN_SESSION_ID] as? String
        val cols = session.attributes[AdminTerminalWsHandshakeInterceptor.ATTR_INITIAL_COLS] as? Int ?: 100
        val rows = session.attributes[AdminTerminalWsHandshakeInterceptor.ATTR_INITIAL_ROWS] as? Int ?: 30
        if (agentId == null || adminSessionId == null) {
            session.close(CloseStatus.SERVER_ERROR)
            return
        }

        relayService.openSession(
            agentId = agentId,
            adminSessionId = adminSessionId,
            browserSession = session,
            cols = cols,
            rows = rows
        )
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val frame = try {
            objectMapper.readValue(message.payload, TerminalClientFrame::class.java)
        } catch (ex: Exception) {
            log.debug("Invalid terminal client frame on session {}", session.id, ex)
            return
        }

        when (frame.type) {
            "input" -> relayService.handleBrowserInput(session.id, frame.dataB64)
            "resize" -> relayService.handleBrowserResize(session.id, frame.cols, frame.rows)
            "ping" -> relayService.handleBrowserPing(session.id)
        }
    }

    override fun handlePongMessage(session: WebSocketSession, message: PongMessage) {
        relayService.handleBrowserPong(session.id)
    }

    override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        log.debug("Terminal WebSocket transport error on session {}", session.id, exception)
        relayService.closeFromBrowser(session.id, "browser_transport_error")
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        relayService.closeFromBrowser(session.id, "browser_closed")
    }
}
