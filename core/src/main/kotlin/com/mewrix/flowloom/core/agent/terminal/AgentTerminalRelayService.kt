package com.mewrix.flowloom.core.agent.terminal

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.ws.AgentWsDisconnectedEvent
import com.mewrix.flowloom.core.agent.ws.AgentWsRegistry
import com.mewrix.flowloom.core.agent.ws.AgentWsServerFrame
import com.mewrix.flowloom.core.auth.AuthErrorCode
import com.mewrix.flowloom.core.auth.SessionService
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 远程登录终端中继服务。
 *
 * 负责在已鉴权的浏览器管理员 WebSocket 会话与对应 Agent 的加密 WebSocket 主通道之间
 * 转发终端控制帧与 PTY I/O 数据帧，并在任一侧断开或管理员会话失效时及时回收双方资源。
 */
@Service
class AgentTerminalRelayService(
    private val agentWsRegistry: AgentWsRegistry,
    private val sessionService: SessionService,
    private val objectMapper: ObjectMapper
) {
    companion object {
        private const val MAX_SESSIONS_PER_AGENT = 8
        private const val MAX_INPUT_BYTES = 32 * 1024
        private const val MIN_COLS = 10
        private const val MAX_COLS = 500
        private const val MIN_ROWS = 4
        private const val MAX_ROWS = 200
        private val OPEN_TIMEOUT = Duration.ofSeconds(10)
        private val KEEPALIVE_TIMEOUT = Duration.ofSeconds(75)

        private val CLOSE_KEEPALIVE_TIMEOUT = CloseStatus(4002, "KEEPALIVE_TIMEOUT")
        private val CLOSE_AGENT_OFFLINE = CloseStatus(4409, "AGENT_OFFLINE")
        private val CLOSE_TERMINAL_ERROR = CloseStatus(4400, "TERMINAL_ERROR")
        private val CLOSE_UNAUTHORIZED = CloseStatus(4401, "UNAUTHORIZED")
        private val CLOSE_OPEN_TIMEOUT = CloseStatus(4504, "TERMINAL_OPEN_TIMEOUT")
    }

    private enum class SessionState {
        OPENING,
        OPEN,
        CLOSED
    }

    private class RelaySession(
        val sessionId: String,
        val agentId: String,
        val agentWsSessionId: String,
        val adminSessionId: String,
        val browserSession: WebSocketSession,
        val createdAt: Instant = Instant.now()
    ) {
        private val sendLock = Any()

        @Volatile
        var state: SessionState = SessionState.OPENING

        @Volatile
        var lastActivityAt: Instant = createdAt
            private set

        fun touch() {
            lastActivityAt = Instant.now()
        }

        fun sendPing(): Boolean {
            synchronized(sendLock) {
                if (!browserSession.isOpen) {
                    return false
                }
                return try {
                    browserSession.sendMessage(PingMessage())
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        fun sendToBrowser(payload: String): Boolean {
            synchronized(sendLock) {
                if (!browserSession.isOpen) {
                    return false
                }
                return try {
                    browserSession.sendMessage(TextMessage(payload))
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        fun closeBrowserQuietly(status: CloseStatus) {
            try {
                if (browserSession.isOpen) {
                    browserSession.close(status)
                }
            } catch (_: Exception) {
                // 忽略关闭浏览器 WS 时的异常
            }
        }
    }

    private val log = LoggerFactory.getLogger(AgentTerminalRelayService::class.java)
    private val sessionsById = ConcurrentHashMap<String, RelaySession>()
    private val sessionIdByBrowserWsId = ConcurrentHashMap<String, String>()

    fun openSession(
        agentId: String,
        adminSessionId: String,
        browserSession: WebSocketSession,
        cols: Int,
        rows: Int
    ) {
        val activeAgent = agentWsRegistry.getActive(agentId)
        if (activeAgent == null) {
            sendFrameAndClose(
                browserSession = browserSession,
                frame = TerminalServerFrame(
                    type = "error",
                    code = AgentErrorCode.AGENT_OFFLINE.getCode(),
                    message = "Agent is not connected over WebSocket"
                ),
                closeStatus = CLOSE_AGENT_OFFLINE
            )
            return
        }

        val currentCount = sessionsById.values.count {
            it.agentId == agentId && it.state != SessionState.CLOSED
        }
        if (currentCount >= MAX_SESSIONS_PER_AGENT) {
            sendFrameAndClose(
                browserSession = browserSession,
                frame = TerminalServerFrame(
                    type = "error",
                    code = AgentErrorCode.TERMINAL_SESSION_LIMIT.getCode(),
                    message = "Too many active terminal sessions for this agent"
                ),
                closeStatus = CLOSE_TERMINAL_ERROR
            )
            return
        }

        val sessionId = UUID.randomUUID().toString()
        val relay = RelaySession(
            sessionId = sessionId,
            agentId = agentId,
            agentWsSessionId = activeAgent.session.id,
            adminSessionId = adminSessionId,
            browserSession = browserSession
        )

        sessionsById[sessionId] = relay
        sessionIdByBrowserWsId[browserSession.id] = sessionId

        val openFrame = AgentWsServerFrame(
            type = "terminal_open",
            id = sessionId,
            sessionId = sessionId,
            cols = cols.coerceIn(MIN_COLS, MAX_COLS),
            rows = rows.coerceIn(MIN_ROWS, MAX_ROWS)
        )
        val sent = activeAgent.sendEncrypted(objectMapper.writeValueAsBytes(openFrame))
        if (!sent) {
            removeSession(sessionId)
            relay.state = SessionState.CLOSED
            sendFrameAndClose(
                browserSession = browserSession,
                frame = TerminalServerFrame(
                    type = "error",
                    code = AgentErrorCode.AGENT_OFFLINE.getCode(),
                    message = "Failed to reach agent WebSocket channel"
                ),
                closeStatus = CLOSE_AGENT_OFFLINE
            )
            return
        }

        log.debug("Requested remote login terminal open: agentId={}, sessionId={}", agentId, sessionId)
    }

    fun handleBrowserInput(browserWsId: String, dataB64: String?) {
        val relay = findActiveByBrowser(browserWsId) ?: return
        relay.touch()
        if (!ensureAdminSessionValid(relay)) {
            return
        }
        if (relay.state != SessionState.OPEN || dataB64.isNullOrEmpty()) {
            return
        }

        val decoded = try {
            Base64.getDecoder().decode(dataB64)
        } catch (_: IllegalArgumentException) {
            sendErrorToBrowser(relay, CommonErrorCode.BAD_REQUEST.getCode(), "Invalid base64 terminal input")
            return
        }
        if (decoded.isEmpty() || decoded.size > MAX_INPUT_BYTES) {
            return
        }

        val activeAgent = agentWsRegistry.getActive(relay.agentId)
        if (activeAgent == null || activeAgent.session.id != relay.agentWsSessionId) {
            terminateByAgentDisconnect(relay, "agent_disconnected")
            return
        }

        val frame = AgentWsServerFrame(
            type = "terminal_input",
            sessionId = relay.sessionId,
            dataB64 = Base64.getEncoder().encodeToString(decoded)
        )
        if (!activeAgent.sendEncrypted(objectMapper.writeValueAsBytes(frame))) {
            terminateByAgentDisconnect(relay, "agent_disconnected")
        }
    }

    fun handleBrowserResize(browserWsId: String, cols: Int?, rows: Int?) {
        val relay = findActiveByBrowser(browserWsId) ?: return
        relay.touch()
        if (!ensureAdminSessionValid(relay)) {
            return
        }
        if (relay.state == SessionState.CLOSED || cols == null || rows == null) {
            return
        }

        val activeAgent = agentWsRegistry.getActive(relay.agentId)
        if (activeAgent == null || activeAgent.session.id != relay.agentWsSessionId) {
            terminateByAgentDisconnect(relay, "agent_disconnected")
            return
        }

        val frame = AgentWsServerFrame(
            type = "terminal_resize",
            sessionId = relay.sessionId,
            cols = cols.coerceIn(MIN_COLS, MAX_COLS),
            rows = rows.coerceIn(MIN_ROWS, MAX_ROWS)
        )
        activeAgent.sendEncrypted(objectMapper.writeValueAsBytes(frame))
    }

    fun handleBrowserPing(browserWsId: String) {
        val relay = findActiveByBrowser(browserWsId) ?: return
        relay.touch()
        if (!ensureAdminSessionValid(relay)) {
            return
        }
        sendToBrowser(relay, TerminalServerFrame(type = "pong", sessionId = relay.sessionId))
    }

    fun handleBrowserPong(browserWsId: String) {
        findActiveByBrowser(browserWsId)?.touch()
    }

    fun closeFromBrowser(browserWsId: String, reason: String = "browser_closed") {
        val sessionId = sessionIdByBrowserWsId.remove(browserWsId) ?: return
        val relay = sessionsById.remove(sessionId) ?: return
        if (relay.state == SessionState.CLOSED) {
            return
        }
        relay.state = SessionState.CLOSED

        sendTerminalCloseToAgent(relay.agentId, relay.agentWsSessionId, relay.sessionId, reason)
        relay.closeBrowserQuietly(CloseStatus.NORMAL)
        log.debug(
            "Closed terminal session from browser: agentId={}, sessionId={}, reason={}",
            relay.agentId,
            sessionId,
            reason
        )
    }

    fun handleAgentTerminalOpened(
        agentId: String,
        agentWsSessionId: String,
        sessionId: String?,
        ok: Boolean,
        code: String?,
        message: String?
    ) {
        if (sessionId.isNullOrBlank()) {
            return
        }
        val relay = sessionsById[sessionId] ?: return
        if (relay.agentId != agentId || relay.agentWsSessionId != agentWsSessionId) {
            return
        }
        if (relay.state != SessionState.OPENING) {
            return
        }

        if (ok) {
            relay.touch()
            relay.state = SessionState.OPEN
            sendToBrowser(relay, TerminalServerFrame(type = "ready", sessionId = sessionId))
            log.info("Remote login terminal opened: agentId={}, sessionId={}", agentId, sessionId)
            return
        }

        removeSession(sessionId)
        relay.state = SessionState.CLOSED
        sendToBrowser(
            relay,
            TerminalServerFrame(
                type = "error",
                sessionId = sessionId,
                code = code ?: AgentErrorCode.TERMINAL_UNAVAILABLE.getCode(),
                message = message ?: "Failed to open remote login terminal"
            )
        )
        relay.closeBrowserQuietly(CLOSE_TERMINAL_ERROR)
    }

    fun handleAgentTerminalOutput(
        agentId: String,
        agentWsSessionId: String,
        sessionId: String?,
        dataB64: String?
    ) {
        if (sessionId.isNullOrBlank() || dataB64.isNullOrEmpty()) {
            return
        }
        val relay = sessionsById[sessionId] ?: return
        if (relay.agentId != agentId || relay.agentWsSessionId != agentWsSessionId || relay.state == SessionState.CLOSED) {
            return
        }

        relay.touch()
        if (!sendToBrowser(relay, TerminalServerFrame(type = "output", sessionId = sessionId, dataB64 = dataB64))) {
            closeFromBrowser(relay.browserSession.id, "browser_write_failed")
        }
    }

    fun handleAgentTerminalClosed(
        agentId: String,
        agentWsSessionId: String,
        sessionId: String?,
        exitCode: Int?,
        reason: String?
    ) {
        if (sessionId.isNullOrBlank()) {
            return
        }
        val relay = sessionsById[sessionId] ?: return
        if (relay.agentId != agentId || relay.agentWsSessionId != agentWsSessionId) {
            return
        }

        removeSession(sessionId)
        if (relay.state == SessionState.CLOSED) {
            return
        }
        relay.state = SessionState.CLOSED

        sendToBrowser(
            relay,
            TerminalServerFrame(
                type = "closed",
                sessionId = sessionId,
                exitCode = exitCode,
                reason = reason ?: "process_exited"
            )
        )
        relay.closeBrowserQuietly(CloseStatus.NORMAL)
        log.info(
            "Remote login terminal closed by agent: agentId={}, sessionId={}, reason={}",
            agentId,
            sessionId,
            reason
        )
    }

    @EventListener
    fun onAgentWsDisconnected(event: AgentWsDisconnectedEvent) {
        val matching = sessionsById.values.filter {
            it.agentId == event.agentId && it.agentWsSessionId == event.agentWsSessionId
        }
        for (relay in matching) {
            terminateByAgentDisconnect(relay, event.reason)
        }
    }

    @Scheduled(fixedDelay = 25_000, initialDelay = 25_000)
    fun maintainOpenSessions() {
        val now = Instant.now()
        for (relay in sessionsById.values) {
            if (relay.state != SessionState.OPEN) {
                continue
            }
            if (!relay.browserSession.isOpen) {
                closeFromBrowser(relay.browserSession.id, "browser_closed")
                continue
            }
            if (!ensureAdminSessionValid(relay)) {
                continue
            }
            if (Duration.between(relay.lastActivityAt, now) > KEEPALIVE_TIMEOUT) {
                log.info(
                    "Closing stale terminal WebSocket session due to keepalive timeout: agentId={}, sessionId={}",
                    relay.agentId,
                    relay.sessionId
                )
                terminateByKeepaliveTimeout(relay)
                continue
            }
            if (!relay.sendPing()) {
                closeFromBrowser(relay.browserSession.id, "browser_ping_failed")
            }
        }
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    fun cleanUpStaleOpeningSessions() {
        val now = Instant.now()
        for (relay in sessionsById.values) {
            if (relay.state == SessionState.OPENING && Duration.between(relay.createdAt, now) > OPEN_TIMEOUT) {
                removeSession(relay.sessionId)
                relay.state = SessionState.CLOSED
                sendToBrowser(
                    relay,
                    TerminalServerFrame(
                        type = "error",
                        sessionId = relay.sessionId,
                        code = AgentErrorCode.TERMINAL_OPEN_TIMEOUT.getCode(),
                        message = "Timed out waiting for agent terminal"
                    )
                )
                relay.closeBrowserQuietly(CLOSE_OPEN_TIMEOUT)
                sendTerminalCloseToAgent(relay.agentId, relay.agentWsSessionId, relay.sessionId, "open_timeout")
            }
        }
    }

    private fun ensureAdminSessionValid(relay: RelaySession): Boolean {
        if (sessionService.validateSession(relay.adminSessionId)) {
            return true
        }
        removeSession(relay.sessionId)
        relay.state = SessionState.CLOSED
        sendToBrowser(
            relay,
            TerminalServerFrame(
                type = "error",
                sessionId = relay.sessionId,
                code = AuthErrorCode.UNAUTHORIZED.getCode(),
                message = "Admin session expired"
            )
        )
        relay.closeBrowserQuietly(CLOSE_UNAUTHORIZED)
        sendTerminalCloseToAgent(relay.agentId, relay.agentWsSessionId, relay.sessionId, "admin_unauthorized")
        return false
    }

    private fun terminateByKeepaliveTimeout(relay: RelaySession) {
        removeSession(relay.sessionId)
        if (relay.state == SessionState.CLOSED) {
            return
        }
        relay.state = SessionState.CLOSED
        relay.closeBrowserQuietly(CLOSE_KEEPALIVE_TIMEOUT)
        sendTerminalCloseToAgent(relay.agentId, relay.agentWsSessionId, relay.sessionId, "keepalive_timeout")
    }

    private fun terminateByAgentDisconnect(relay: RelaySession, reason: String) {
        removeSession(relay.sessionId)
        if (relay.state == SessionState.CLOSED) {
            return
        }
        relay.state = SessionState.CLOSED
        sendToBrowser(
            relay,
            TerminalServerFrame(
                type = "closed",
                sessionId = relay.sessionId,
                reason = reason
            )
        )
        relay.closeBrowserQuietly(CLOSE_AGENT_OFFLINE)
    }

    private fun sendTerminalCloseToAgent(
        agentId: String,
        expectedAgentWsSessionId: String,
        terminalSessionId: String,
        reason: String
    ) {
        val active = agentWsRegistry.getActive(agentId) ?: return
        if (active.session.id != expectedAgentWsSessionId) {
            return
        }
        val frame = AgentWsServerFrame(
            type = "terminal_close",
            sessionId = terminalSessionId,
            reason = reason
        )
        active.sendEncrypted(objectMapper.writeValueAsBytes(frame))
    }

    private fun findActiveByBrowser(browserWsId: String): RelaySession? {
        val sessionId = sessionIdByBrowserWsId[browserWsId] ?: return null
        return sessionsById[sessionId]
    }

    private fun removeSession(sessionId: String) {
        val removed = sessionsById.remove(sessionId) ?: return
        sessionIdByBrowserWsId.remove(removed.browserSession.id, sessionId)
    }

    private fun sendToBrowser(relay: RelaySession, frame: TerminalServerFrame): Boolean =
        relay.sendToBrowser(objectMapper.writeValueAsString(frame))

    private fun sendErrorToBrowser(relay: RelaySession, code: String, message: String) {
        sendToBrowser(
            relay,
            TerminalServerFrame(type = "error", sessionId = relay.sessionId, code = code, message = message)
        )
    }

    private fun sendFrameAndClose(
        browserSession: WebSocketSession,
        frame: TerminalServerFrame,
        closeStatus: CloseStatus
    ) {
        try {
            if (browserSession.isOpen) {
                browserSession.sendMessage(TextMessage(objectMapper.writeValueAsString(frame)))
                browserSession.close(closeStatus)
            }
        } catch (_: Exception) {
            // 忽略关闭浏览器 WS 时的异常
        }
    }
}
