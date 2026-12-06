package com.mewrix.flowloom.core.auth

import com.mewrix.flowloom.core.auth.dto.Session
import com.mewrix.flowloom.core.auth.properties.SessionProperties
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 内存会话与一次性 WS 票据管理服务（单用户，会话只表示“已登录”）。进程重启后所有会话失效，需要重新登录。
 *
 * - 会话 ID：32 字节 SecureRandom，Base64URL 编码，在 Cookie 或登录响应 `token` 中返回；
 * - 内存表 key：会话 ID 的 SHA-256，服务端不保存明文会话 ID；
 * - 一次性 WS 票据：30 秒短效、单次消费，避免长效会话 Token 出现在 WebSocket URL 中；
 * - 过期：读取时惰性判断 + 定时清理；滑动续期按 minRefreshInterval 节流。
 */
@Service
class SessionService(
    private val sessionProperties: SessionProperties
) {
    private val log = LoggerFactory.getLogger(SessionService::class.java)

    private val sessionStore = ConcurrentHashMap<String, Session>()
    private val wsTicketStore = ConcurrentHashMap<String, WsTicketEntry>()
    private val secureRandom = SecureRandom()

    private data class WsTicketEntry(
        val sessionId: String,
        val expiresAt: Instant
    ) {
        fun isExpired(now: Instant): Boolean = !now.isBefore(expiresAt)
    }

    data class IssuedWsTicket(
        val ticket: String,
        val expiresInSeconds: Long
    )

    companion object {
        private const val SESSION_ID_BYTES = 32
        private const val WS_TICKET_TTL_SECONDS = 30L
    }

    /** 创建新会话，返回明文会话 ID（只在此处出现一次，用于写入 Cookie 或返回 Bearer Token） */
    fun createSession(): String {
        val sessionId = generateToken()
        sessionStore[hash(sessionId)] = Session.create(sessionProperties.timeout)
        return sessionId
    }

    /**
     * 校验会话 ID 并按需续期，返回会话是否有效。
     * 不存在或已过期返回 false（过期的顺手删除）。
     * “判断过期 + 续期”在 computeIfPresent 里原子完成，并发请求不会互相覆盖。
     */
    fun validateSession(sessionId: String): Boolean {
        val now = Instant.now()
        return sessionStore.computeIfPresent(hash(sessionId)) { _, session ->
            when {
                session.isExpired(now) -> null
                session.shouldRefresh(sessionProperties.minRefreshInterval, now) ->
                    session.refreshed(sessionProperties.timeout, now)

                else -> session
            }
        } != null
    }

    /**
     * 为当前有效会话签发一次性短效 WebSocket 握手票据（30 秒内单次消费有效）。
     */
    fun createWsTicket(sessionId: String): IssuedWsTicket? {
        if (!validateSession(sessionId)) {
            return null
        }
        val ticket = generateToken()
        val expiresAt = Instant.now().plusSeconds(WS_TICKET_TTL_SECONDS)
        wsTicketStore[hash(ticket)] = WsTicketEntry(sessionId = sessionId, expiresAt = expiresAt)
        return IssuedWsTicket(ticket = ticket, expiresInSeconds = WS_TICKET_TTL_SECONDS)
    }

    /**
     * 原子消费一次性 WebSocket 票据；若票据有效且关联的管理员会话仍有效则返回对应 `sessionId`。
     */
    fun consumeWsTicket(ticket: String): String? {
        val entry = wsTicketStore.remove(hash(ticket)) ?: return null
        if (entry.isExpired(Instant.now())) {
            return null
        }
        return if (validateSession(entry.sessionId)) entry.sessionId else null
    }

    fun removeSession(sessionId: String) {
        sessionStore.remove(hash(sessionId))
        wsTicketStore.entries.removeIf { it.value.sessionId == sessionId }
    }

    /** 让所有会话及未消费票据失效（例如修改密码后） */
    fun removeAllSessions() {
        sessionStore.clear()
        wsTicketStore.clear()
    }

    @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.MINUTES)
    fun cleanUpExpiredSessions() {
        val now = Instant.now()
        val before = sessionStore.size
        sessionStore.values.removeIf { it.isExpired(now) }
        val removed = before - sessionStore.size
        if (removed > 0) {
            log.debug("Cleaned up {} expired session(s)", removed)
        }
        wsTicketStore.values.removeIf { it.isExpired(now) }
    }

    private fun generateToken(): String =
        EncodingSupport.encodeBase64Url(ByteArray(SESSION_ID_BYTES).also(secureRandom::nextBytes))

    private fun hash(raw: String): String =
        EncodingSupport.encodeBase64Url(
            MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        )
}
