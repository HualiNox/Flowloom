package com.mewrix.flowloom.core.agent.ws

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.AgentProtocolController
import com.mewrix.flowloom.core.agent.AgentService
import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.agent.filter.AgentAuthFilter
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.stereotype.Component
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.server.HandshakeInterceptor
import tools.jackson.databind.ObjectMapper

/**
 * Agent WebSocket 握手拦截器。
 *
 * 在 HTTP `101 Switching Protocols` 升级前完成：
 * - `X-Agent-Id`、`X-Ephemeral-Pubkey`、`X-Timestamp`、`X-Nonce`、`X-Signature` 格式与 Ed25519 签名校验；
 * - 时间戳窗口与防重放 Nonce 校验；
 * - `agent` 表注册存在性校验；
 * - X25519 + HKDF-SHA256 双向会话密钥派生，并在响应头返回 `X-Server-Pubkey`。
 */
@Component
class AgentWsHandshakeInterceptor(
    private val agentChallengeCrypto: AgentChallengeCrypto,
    private val agentMapper: AgentMapper,
    private val agentService: AgentService,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : HandshakeInterceptor {

    private val log = LoggerFactory.getLogger(AgentWsHandshakeInterceptor::class.java)

    companion object {
        const val ATTR_AGENT_ID = "flowloom.agent.ws.id"
        const val ATTR_CRYPTO_SESSION = "flowloom.agent.ws.cryptoSession"
        private const val WS_ENDPOINT_PATH = "/api/v1/agent/ws"
    }

    override fun beforeHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        attributes: MutableMap<String, Any>
    ): Boolean {
        val timestamp = request.headers.getFirst(AgentAuthFilter.HEADER_TIMESTAMP)?.trim()?.takeIf { it.isNotEmpty() }
        val nonce = request.headers.getFirst(AgentProtocolController.HEADER_NONCE)?.trim()?.takeIf { it.isNotEmpty() }
        val ephemeralPubKeyHeader = request.headers.getFirst(AgentAuthFilter.HEADER_EPHEMERAL_PUBKEY)
            ?.trim()?.takeIf { it.isNotEmpty() }
        val signatureHeader = request.headers.getFirst(AgentAuthFilter.HEADER_SIGNATURE)
        val agentIdHeader = request.headers.getFirst(AgentAuthFilter.HEADER_AGENT_ID)

        if (timestamp == null) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_REQUEST_TIMESTAMP)
            return false
        }
        if (nonce == null) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_REQUEST_NONCE)
            return false
        }

        val clientEphemeralPubKey = agentChallengeCrypto.parseX25519PublicKey(ephemeralPubKeyHeader)
        if (clientEphemeralPubKey == null || ephemeralPubKeyHeader == null) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_PUBLIC_KEY)
            return false
        }

        val signature = agentChallengeCrypto.parseEd25519Signature(signatureHeader)
        if (signature == null) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_SIGNATURE)
            return false
        }

        val ed25519PublicKey = agentChallengeCrypto.parseEd25519PublicKey(agentIdHeader)
        if (ed25519PublicKey == null) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_PUBLIC_KEY)
            return false
        }

        val canonicalSignedMessage = "GET\n$WS_ENDPOINT_PATH\n$timestamp\n$nonce\n$ephemeralPubKeyHeader"
            .toByteArray(Charsets.UTF_8)
        if (!agentChallengeCrypto.verifyEd25519Signature(ed25519PublicKey, canonicalSignedMessage, signature)) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_SIGNATURE)
            return false
        }

        val replayError = agentService.validateAndConsumeWsHandshakeNonce(timestamp, nonce)
        if (replayError != null) {
            reject(response, HttpStatus.BAD_REQUEST, replayError)
            return false
        }

        val canonicalAgentId = EncodingSupport.encodeBase64Url(ed25519PublicKey)
        val registered = try {
            agentMapper.existsById(canonicalAgentId)
        } catch (ex: RuntimeException) {
            log.error("Failed to verify registered agent in database during WS handshake", ex)
            reject(response, HttpStatus.INTERNAL_SERVER_ERROR, CommonErrorCode.INTERNAL_ERROR)
            return false
        }
        if (!registered) {
            reject(response, HttpStatus.NOT_FOUND, AgentErrorCode.AGENT_NOT_FOUND)
            return false
        }

        val handshake = agentChallengeCrypto.deriveWsSessionKeys(clientEphemeralPubKey)
        if (handshake == null) {
            reject(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_PUBLIC_KEY)
            return false
        }

        response.headers.set(AgentProtocolController.HEADER_SERVER_PUBKEY, handshake.serverPubKey)
        response.headers.set(HttpHeaders.CACHE_CONTROL, "no-store")
        attributes[ATTR_AGENT_ID] = canonicalAgentId
        attributes[ATTR_CRYPTO_SESSION] = handshake.session
        return true
    }

    override fun afterHandshake(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
        wsHandler: WebSocketHandler,
        exception: Exception?
    ) {
        if (exception != null) {
            log.debug("WebSocket handshake failed for {}", request.uri, exception)
        }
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
