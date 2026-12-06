package com.mewrix.flowloom.core.agent.ws

import com.mewrix.flowloom.core.agent.crypto.AgentWsCryptoSession
import com.mewrix.flowloom.core.agent.dto.response.AgentTransport
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.WebSocketSession
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

data class AgentConnectionState(
    val online: Boolean,
    val transport: AgentTransport
)

data class AgentWsDisconnectedEvent(
    val agentId: String,
    val agentWsSessionId: String,
    val reason: String
)

/**
 * 内存中的 Agent WebSocket 活跃会话注册表，负责：
 * - 维护每个 `agentId` 当前唯一活跃的加密 WS 连接（新连接自动替换旧连接）；
 * - 序列化单条连接的出站写入与帧序号递增；
 * - 定时发送 WS Ping 保活并清理僵死连接；
 * - 结合 WS 连接态与近期心跳时间推导设备实时在线状态与传输方式；
 * - 连接断开或替换时发布 [AgentWsDisconnectedEvent]，通知关联的终端会话清理释放。
 */
@Component
class AgentWsRegistry(
    private val eventPublisher: ApplicationEventPublisher
) {
    companion object {
        private val ONLINE_HEARTBEAT_WINDOW = Duration.ofSeconds(30)
        private val KEEPALIVE_TIMEOUT = Duration.ofSeconds(60)
        private val CLOSE_SUPERSEDED = CloseStatus(4001, "SUPERSEDED")
        private val CLOSE_KEEPALIVE_TIMEOUT = CloseStatus(4002, "KEEPALIVE_TIMEOUT")
        private val CLOSE_AGENT_NOT_FOUND = CloseStatus(4004, "AGENT_NOT_FOUND")
    }

    private val log = LoggerFactory.getLogger(AgentWsRegistry::class.java)
    private val activeSessions = ConcurrentHashMap<String, ActiveAgentSession>()
    private val lastCleanDisconnectAt = ConcurrentHashMap<String, Instant>()

    fun register(
        agentId: String,
        session: WebSocketSession,
        cryptoSession: AgentWsCryptoSession
    ): ActiveAgentSession {
        val now = Instant.now()
        val active = ActiveAgentSession(
            agentId = agentId,
            session = session,
            cryptoSession = cryptoSession,
            connectedAt = now
        )

        val previous = activeSessions.put(agentId, active)
        lastCleanDisconnectAt.remove(agentId)
        if (previous != null && previous.session.id != session.id) {
            previous.closeQuietly(CLOSE_SUPERSEDED)
            eventPublisher.publishEvent(
                AgentWsDisconnectedEvent(agentId, previous.session.id, "agent_superseded")
            )
        }
        return active
    }

    fun getActive(agentId: String): ActiveAgentSession? =
        activeSessions[agentId]?.takeIf { it.session.isOpen }

    fun touch(agentId: String, sessionId: String) {
        val active = activeSessions[agentId] ?: return
        if (active.session.id == sessionId) {
            active.touch()
        }
    }

    fun unregister(agentId: String, sessionId: String, status: CloseStatus?) {
        val current = activeSessions[agentId] ?: return
        if (current.session.id != sessionId) {
            return
        }
        if (activeSessions.remove(agentId, current)) {
            current.cryptoSession.close()
            if (isCleanDisconnect(status)) {
                lastCleanDisconnectAt[agentId] = Instant.now()
            }
            eventPublisher.publishEvent(
                AgentWsDisconnectedEvent(agentId, sessionId, "agent_disconnected")
            )
        }
    }

    fun closeForDeletedAgent(agentId: String) {
        lastCleanDisconnectAt.remove(agentId)
        val removed = activeSessions.remove(agentId) ?: return
        removed.closeQuietly(CLOSE_AGENT_NOT_FOUND)
        eventPublisher.publishEvent(
            AgentWsDisconnectedEvent(agentId, removed.session.id, "agent_deleted")
        )
    }

    fun resolveConnectionState(
        agentId: String,
        lastHeartbeatAt: Instant?,
        now: Instant = Instant.now()
    ): AgentConnectionState {
        if (getActive(agentId) != null) {
            return AgentConnectionState(online = true, transport = AgentTransport.WS)
        }

        if (lastHeartbeatAt == null) {
            return AgentConnectionState(online = false, transport = AgentTransport.OFFLINE)
        }

        val elapsed = Duration.between(lastHeartbeatAt, now)
        if (elapsed.isNegative || elapsed <= ONLINE_HEARTBEAT_WINDOW) {
            val cleanDisconnectedAt = lastCleanDisconnectAt[agentId]
            if (cleanDisconnectedAt != null && !lastHeartbeatAt.isAfter(cleanDisconnectedAt)) {
                return AgentConnectionState(online = false, transport = AgentTransport.OFFLINE)
            }
            return AgentConnectionState(online = true, transport = AgentTransport.HTTP)
        }

        return AgentConnectionState(online = false, transport = AgentTransport.OFFLINE)
    }

    @Scheduled(fixedDelay = 20_000, initialDelay = 20_000)
    fun maintainSessions() {
        val now = Instant.now()
        for ((agentId, active) in activeSessions.entries) {
            if (!active.session.isOpen) {
                if (activeSessions.remove(agentId, active)) {
                    active.cryptoSession.close()
                    eventPublisher.publishEvent(
                        AgentWsDisconnectedEvent(agentId, active.session.id, "agent_disconnected")
                    )
                }
                continue
            }

            if (Duration.between(active.lastActivityAt, now) > KEEPALIVE_TIMEOUT) {
                log.info("Closing stale agent WebSocket session for {} due to keepalive timeout", agentId)
                if (activeSessions.remove(agentId, active)) {
                    active.closeQuietly(CLOSE_KEEPALIVE_TIMEOUT)
                    eventPublisher.publishEvent(
                        AgentWsDisconnectedEvent(agentId, active.session.id, "keepalive_timeout")
                    )
                }
                continue
            }

            if (!active.sendPing()) {
                log.debug("Failed to send keepalive ping to agent {}, closing session", agentId)
                if (activeSessions.remove(agentId, active)) {
                    active.closeQuietly(CLOSE_KEEPALIVE_TIMEOUT)
                    eventPublisher.publishEvent(
                        AgentWsDisconnectedEvent(agentId, active.session.id, "keepalive_timeout")
                    )
                }
            }
        }
    }

    private fun isCleanDisconnect(status: CloseStatus?): Boolean =
        status != null && (status.code == CloseStatus.NORMAL.code || status.code == CloseStatus.GOING_AWAY.code)

    class ActiveAgentSession(
        val agentId: String,
        val session: WebSocketSession,
        val cryptoSession: AgentWsCryptoSession,
        val connectedAt: Instant
    ) {
        private val sendLock = Any()

        @Volatile
        var lastActivityAt: Instant = connectedAt
            private set

        fun touch() {
            lastActivityAt = Instant.now()
        }

        fun sendEncrypted(plaintext: ByteArray): Boolean {
            synchronized(sendLock) {
                if (!session.isOpen) {
                    return false
                }
                return try {
                    val encrypted = cryptoSession.encryptServerFrame(plaintext)
                    session.sendMessage(BinaryMessage(encrypted))
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        fun sendPing(): Boolean {
            synchronized(sendLock) {
                if (!session.isOpen) {
                    return false
                }
                return try {
                    session.sendMessage(PingMessage())
                    true
                } catch (_: IOException) {
                    false
                } catch (_: IllegalStateException) {
                    false
                }
            }
        }

        fun closeQuietly(status: CloseStatus) {
            try {
                if (session.isOpen) {
                    session.close(status)
                }
            } catch (_: Exception) {
                // 忽略关闭底层连接时的异常
            } finally {
                cryptoSession.close()
            }
        }
    }
}
