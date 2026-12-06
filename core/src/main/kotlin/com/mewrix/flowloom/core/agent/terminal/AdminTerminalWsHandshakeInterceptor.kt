package com.mewrix.flowloom.core.agent.terminal

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.AgentService
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.auth.AuthErrorCode
import com.mewrix.flowloom.core.auth.SessionCookieManager
import com.mewrix.flowloom.core.auth.SessionService
import com.mewrix.flowloom.core.bootstrap.instance.InstanceService
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.CorsProperties
import com.mewrix.flowloom.core.common.http.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.http.server.ServletServerHttpRequest
import org.springframework.stereotype.Component
import org.springframework.util.AntPathMatcher
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.server.HandshakeInterceptor
import tools.jackson.databind.ObjectMapper
import java.net.URI

/**
 * 浏览器管理端远程终端 WebSocket 握手拦截器。
 *
 * 在升级前校验：
 * - 管理员会话凭证有效（`Authorization: Bearer`、会话 Cookie 或一次性 `?ticket=...`）；
 * - 请求 Origin 符合同源 / 实例访问地址 / 本地开发回环 / CORS 白名单（防 CSWSH）；
 * - 路径参数 `{agentId}` 格式合法且设备已存在。
 */
@Component
class AdminTerminalWsHandshakeInterceptor(
    private val sessionCookieManager: SessionCookieManager,
    private val sessionService: SessionService,
    private val instanceService: InstanceService,
    private val corsProperties: CorsProperties,
    private val agentService: AgentService,
    private val agentMapper: AgentMapper,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : HandshakeInterceptor {

    private val log = LoggerFactory.getLogger(AdminTerminalWsHandshakeInterceptor::class.java)
    private val pathMatcher = AntPathMatcher()

    companion object {
        const val ATTR_AGENT_ID = "flowloom.terminal.agentId"
        const val ATTR_ADMIN_SESSION_ID = "flowloom.terminal.adminSessionId"
        const val ATTR_INITIAL_COLS = "flowloom.terminal.initialCols"
        const val ATTR_INITIAL_ROWS = "flowloom.terminal.initialRows"

        private const val PATH_PATTERN = "/api/v1/agents/{agentId}/terminal/ws"
        private const val DEFAULT_COLS = 100
        private const val DEFAULT_ROWS = 30
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]")
    }

    override fun beforeHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        attributes: MutableMap<String, Any>
    ): Boolean {
        val servletRequest = (request as? ServletServerHttpRequest)?.servletRequest
        if (servletRequest == null) {
            reject(response, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST)
            return false
        }

        if (!isAllowedOrigin(request)) {
            log.warn("Rejected terminal WebSocket handshake due to disallowed Origin: {}", request.headers.origin)
            reject(response, HttpStatus.FORBIDDEN, AuthErrorCode.UNAUTHORIZED)
            return false
        }

        val sessionId = resolveAuthenticatedSessionId(servletRequest)
        if (sessionId == null) {
            reject(response, HttpStatus.UNAUTHORIZED, AuthErrorCode.UNAUTHORIZED)
            return false
        }

        val relativePath = servletRequest.requestURI.removePrefix(servletRequest.contextPath)
        if (!pathMatcher.match(PATH_PATTERN, relativePath)) {
            reject(response, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST)
            return false
        }
        val agentId = pathMatcher.extractUriTemplateVariables(PATH_PATTERN, relativePath)["agentId"]
        if (agentId.isNullOrEmpty() || !agentService.isValidAgentIdFormat(agentId)) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_AGENT_ID)
            return false
        }

        val exists = try {
            agentMapper.existsById(agentId)
        } catch (ex: RuntimeException) {
            log.error("Failed to check agent existence during terminal WS handshake", ex)
            reject(response, HttpStatus.INTERNAL_SERVER_ERROR, CommonErrorCode.INTERNAL_ERROR)
            return false
        }
        if (!exists) {
            reject(response, HttpStatus.NOT_FOUND, AgentErrorCode.AGENT_NOT_FOUND)
            return false
        }

        val cols = servletRequest.getParameter("cols")?.toIntOrNull()?.coerceIn(10, 500) ?: DEFAULT_COLS
        val rows = servletRequest.getParameter("rows")?.toIntOrNull()?.coerceIn(4, 200) ?: DEFAULT_ROWS

        attributes[ATTR_AGENT_ID] = agentId
        attributes[ATTR_ADMIN_SESSION_ID] = sessionId
        attributes[ATTR_INITIAL_COLS] = cols
        attributes[ATTR_INITIAL_ROWS] = rows
        return true
    }

    override fun afterHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        exception: Exception?
    ) {
        if (exception != null) {
            log.debug("Terminal WebSocket handshake failed for {}", request.uri, exception)
        }
    }

    private fun resolveAuthenticatedSessionId(servletRequest: jakarta.servlet.http.HttpServletRequest): String? {
        val headerOrCookieToken = sessionCookieManager.resolveToken(servletRequest)
        if (headerOrCookieToken != null && sessionService.validateSession(headerOrCookieToken)) {
            return headerOrCookieToken
        }
        val ticket = servletRequest.getParameter("ticket")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return sessionService.consumeWsTicket(ticket)
    }

    private fun isAllowedOrigin(request: ServerHttpRequest): Boolean {
        val rawOrigin = request.headers.origin?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val originUri = runCatching { URI.create(rawOrigin) }.getOrNull() ?: return false
        val originHost = originUri.host?.lowercase() ?: return false
        val requestHost = request.uri.host?.lowercase()

        if (requestHost != null && originHost == requestHost) {
            return true
        }
        if (originHost in LOOPBACK_HOSTS && requestHost in LOOPBACK_HOSTS) {
            return true
        }

        val instanceUrl = instanceService.snapshot().url
        val instanceHost = instanceUrl?.let { runCatching { URI.create(it).host?.lowercase() }.getOrNull() }
        if (instanceHost != null && originHost == instanceHost) {
            return true
        }

        return corsProperties.buildCorsConfiguration(instanceUrl).checkOrigin(rawOrigin) != null
    }

    private fun reject(response: ServerHttpResponse, status: HttpStatus, errorCode: ErrorCode) {
        response.setStatusCode(status)
        response.headers.contentType = MediaType.APPLICATION_JSON
        response.headers.set(HttpHeaders.CACHE_CONTROL, "no-store")
        val bodyBytes = objectMapper.writeValueAsBytes(apiResponseFactory.error<Unit>(errorCode))
        response.body.write(bodyBytes)
        response.body.flush()
    }
}
