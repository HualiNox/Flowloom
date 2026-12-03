package com.mewrix.flowloom.core.agent.filter

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.agent.properties.AgentProperties
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.time.Instant
import java.util.Collections
import java.util.Enumeration
import kotlin.math.abs

/**
 * Agent <-> Server 签名接口鉴权过滤器。
 *
 * 针对 `/api/v1/agent/register/confirm`、`/api/v1/agent/heartbeat` 与 `/api/v1/agent/metadata`：
 * - 读取原始请求体字节流并缓存以便后续 Controller 正常解析 JSON；
 * - 校验 `X-Timestamp`、`X-Ephemeral-Pubkey`、`X-Signature` 与自定义头 `X-Agent-Id`（Ed25519 公钥）；
 * - 使用 `X-Agent-Id` 对应的 Ed25519 公钥验证请求体原始字节签名；
 * - 对已注册设备接口（`/heartbeat`、`/metadata`）额外校验 `X-Agent-Id` 是否对应系统中已注册的设备（`/register/confirm` 尚处于确认落库前，不校验 `agent` 表存在性）；
 * - 鉴权通过后将规范化的 `agentId` 与客户端临时 X25519 公钥写入请求属性，供后处理加密过滤器与 Controller 使用。
 */
@Component
@Order(30)
class AgentAuthFilter(
    private val agentProperties: AgentProperties,
    private val agentChallengeCrypto: AgentChallengeCrypto,
    private val agentMapper: AgentMapper,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : OncePerRequestFilter() {

    private val log = LoggerFactory.getLogger(AgentAuthFilter::class.java)

    companion object {
        const val HEADER_AGENT_ID = "X-Agent-Id"
        const val HEADER_EPHEMERAL_PUBKEY = "X-Ephemeral-Pubkey"
        const val HEADER_TIMESTAMP = "X-Timestamp"
        const val HEADER_SIGNATURE = "X-Signature"

        const val ATTR_AGENT_ID = "flowloom.agent.id"
        const val ATTR_CLIENT_EPHEMERAL_PUBKEY = "flowloom.agent.clientEphemeralPubKey"

        private val CONFIRM_ENDPOINT = "${HttpMethod.POST.name()} /api/v1/agent/register/confirm"

        /** 需要校验证书身份已在 `agent` 表注册的设备运行态接口 */
        private val REGISTERED_AGENT_ENDPOINTS = setOf(
            "${HttpMethod.POST.name()} /api/v1/agent/heartbeat",
            "${HttpMethod.PUT.name()} /api/v1/agent/metadata"
        )

        /** 全部由本过滤器拦截鉴权的 Agent 签名接口（shouldNotFilter 仅放行其余接口） */
        val SIGNED_AGENT_ENDPOINTS = REGISTERED_AGENT_ENDPOINTS + CONFIRM_ENDPOINT
    }

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val path = request.requestURI.removePrefix(request.contextPath)
        // `!in` 表示：只有不在 SIGNED_AGENT_ENDPOINTS 中的请求才跳过本过滤器；
        // SIGNED_AGENT_ENDPOINTS 中的接口均会进入 doFilterInternal 执行鉴权。
        return "${request.method} $path" !in SIGNED_AGENT_ENDPOINTS
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val rawBody = request.inputStream.readAllBytes()
        if (rawBody.isEmpty()) {
            writeError(response, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST)
            return
        }

        val now = Instant.now()
        if (!isValidTimestamp(request.getHeader(HEADER_TIMESTAMP), now)) {
            writeError(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_REQUEST_TIMESTAMP)
            return
        }

        val clientEphemeralPubKey = agentChallengeCrypto.parseX25519PublicKey(
            request.getHeader(HEADER_EPHEMERAL_PUBKEY)
        )
        if (clientEphemeralPubKey == null) {
            writeError(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_PUBLIC_KEY)
            return
        }

        val signature = agentChallengeCrypto.parseEd25519Signature(
            request.getHeader(HEADER_SIGNATURE)
        )
        if (signature == null) {
            writeError(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_SIGNATURE)
            return
        }

        val ed25519PublicKey = agentChallengeCrypto.parseEd25519PublicKey(
            request.getHeader(HEADER_AGENT_ID)
        )
        if (ed25519PublicKey == null) {
            writeError(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_PUBLIC_KEY)
            return
        }

        if (!agentChallengeCrypto.verifyEd25519Signature(ed25519PublicKey, rawBody, signature)) {
            writeError(response, HttpStatus.BAD_REQUEST, AgentErrorCode.INVALID_SIGNATURE)
            return
        }

        val canonicalAgentId = EncodingSupport.encodeBase64Url(ed25519PublicKey)
        val endpoint = "${request.method} ${request.requestURI.removePrefix(request.contextPath)}"
        if (endpoint in REGISTERED_AGENT_ENDPOINTS) {
            val registered = try {
                agentMapper.existsById(canonicalAgentId)
            } catch (ex: RuntimeException) {
                log.error("Failed to verify registered agent in database for {}", endpoint, ex)
                writeError(response, HttpStatus.INTERNAL_SERVER_ERROR, CommonErrorCode.INTERNAL_ERROR)
                return
            }
            if (!registered) {
                writeError(response, HttpStatus.NOT_FOUND, AgentErrorCode.AGENT_NOT_FOUND)
                return
            }
        }

        request.setAttribute(ATTR_AGENT_ID, canonicalAgentId)
        request.setAttribute(ATTR_CLIENT_EPHEMERAL_PUBKEY, clientEphemeralPubKey)

        filterChain.doFilter(CachedBodyAgentRequestWrapper(request, rawBody, canonicalAgentId), response)
    }

    private fun isValidTimestamp(timestampHeader: String?, now: Instant): Boolean {
        val epochSeconds = timestampHeader?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull() ?: return false
        val skewSeconds = agentProperties.registerTimestampSkew.seconds
        return abs(now.epochSecond - epochSeconds) <= skewSeconds
    }

    private fun writeError(response: HttpServletResponse, status: HttpStatus, errorCode: ErrorCode) {
        response.status = status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        objectMapper.writeValue(
            response.writer,
            apiResponseFactory.error<Unit>(errorCode)
        )
    }

    private class CachedBodyAgentRequestWrapper(
        request: HttpServletRequest,
        private val rawBody: ByteArray,
        private val canonicalAgentId: String
    ) : HttpServletRequestWrapper(request) {

        override fun getInputStream(): ServletInputStream {
            val stream = ByteArrayInputStream(rawBody)
            return object : ServletInputStream() {
                override fun isFinished(): Boolean = stream.available() == 0

                override fun isReady(): Boolean = true

                override fun setReadListener(readListener: ReadListener?) {}

                override fun read(): Int = stream.read()

                override fun read(b: ByteArray, off: Int, len: Int): Int = stream.read(b, off, len)
            }
        }

        override fun getReader(): BufferedReader {
            val charset = characterEncoding?.let(Charset::forName) ?: Charsets.UTF_8
            return BufferedReader(InputStreamReader(inputStream, charset))
        }

        override fun getContentLength(): Int = rawBody.size

        override fun getContentLengthLong(): Long = rawBody.size.toLong()

        override fun getHeader(name: String): String? =
            if (name.equals(HEADER_AGENT_ID, ignoreCase = true)) {
                canonicalAgentId
            } else {
                super.getHeader(name)
            }

        override fun getHeaders(name: String): Enumeration<String> =
            if (name.equals(HEADER_AGENT_ID, ignoreCase = true)) {
                Collections.enumeration(listOf(canonicalAgentId))
            } else {
                super.getHeaders(name)
            }
    }
}
