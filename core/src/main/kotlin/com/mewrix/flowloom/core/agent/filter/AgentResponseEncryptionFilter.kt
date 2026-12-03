package com.mewrix.flowloom.core.agent.filter

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletOutputStream
import jakarta.servlet.WriteListener
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter

/**
 * Agent <-> Server 响应后处理加密过滤器。
 *
 * 在 [AgentAuthFilter] 鉴权通过后拦截下游响应字节流，使用客户端 `X-Ephemeral-Pubkey`
 * 通过 X25519 + HKDF-SHA256（`info = "flowloom-s2c-v1"`）+ AES-256-GCM 加密响应体，
 * 并设置 `X-Server-Pubkey`、`X-Nonce` 与 `Cache-Control: no-store` 响应头。
 */
@Component
@Order(40)
class AgentResponseEncryptionFilter(
    private val agentChallengeCrypto: AgentChallengeCrypto,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : OncePerRequestFilter() {

    companion object {
        const val HEADER_SERVER_PUBKEY = "X-Server-Pubkey"
        const val HEADER_NONCE = "X-Nonce"
    }

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val path = request.requestURI.removePrefix(request.contextPath)
        return "${request.method} $path" !in AgentAuthFilter.SIGNED_AGENT_ENDPOINTS ||
                request.getAttribute(AgentAuthFilter.ATTR_CLIENT_EPHEMERAL_PUBKEY) !is ByteArray
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val wrappedResponse = BufferingResponseWrapper(response)
        filterChain.doFilter(request, wrappedResponse)

        if (response.isCommitted) {
            return
        }

        val plaintext = wrappedResponse.toByteArray()
        if (plaintext.isEmpty()) {
            return
        }

        val clientEphemeralPubKey =
            request.getAttribute(AgentAuthFilter.ATTR_CLIENT_EPHEMERAL_PUBKEY) as? ByteArray
        if (clientEphemeralPubKey == null) {
            response.setContentLength(plaintext.size)
            response.outputStream.write(plaintext)
            response.outputStream.flush()
            return
        }

        val encrypted = agentChallengeCrypto.encryptPayload(clientEphemeralPubKey, plaintext)
        if (encrypted == null) {
            response.status = HttpStatus.BAD_REQUEST.value()
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = Charsets.UTF_8.name()
            val errorBytes = objectMapper.writeValueAsBytes(
                apiResponseFactory.error<Unit>(AgentErrorCode.INVALID_PUBLIC_KEY)
            )
            response.setContentLength(errorBytes.size)
            response.outputStream.write(errorBytes)
            response.outputStream.flush()
            return
        }

        response.setHeader(HEADER_SERVER_PUBKEY, encrypted.serverPubKey)
        response.setHeader(HEADER_NONCE, encrypted.nonce)
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store")
        response.contentType = MediaType.APPLICATION_OCTET_STREAM_VALUE
        response.setContentLength(encrypted.ciphertext.size)
        response.outputStream.write(encrypted.ciphertext)
        response.outputStream.flush()
    }

    private class BufferingResponseWrapper(
        response: HttpServletResponse
    ) : HttpServletResponseWrapper(response) {
        private val buffer = ByteArrayOutputStream(1024)
        private var servletOutputStream: ServletOutputStream? = null
        private var printWriter: PrintWriter? = null

        override fun getOutputStream(): ServletOutputStream {
            check(printWriter == null) { "getWriter() has already been called on this response" }
            return servletOutputStream ?: object : ServletOutputStream() {
                override fun isReady(): Boolean = true

                override fun setWriteListener(writeListener: WriteListener?) {}

                override fun write(b: Int) {
                    buffer.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    buffer.write(b, off, len)
                }
            }.also { servletOutputStream = it }
        }

        override fun getWriter(): PrintWriter {
            check(servletOutputStream == null) { "getOutputStream() has already been called on this response" }
            return printWriter ?: PrintWriter(
                OutputStreamWriter(buffer, characterEncoding ?: Charsets.UTF_8.name())
            ).also { printWriter = it }
        }

        override fun setContentLength(len: Int) {
            // 密文长度不同于明文长度，延后在加密后由外层响应写入实际长度
        }

        override fun setContentLengthLong(len: Long) {
            // 密文长度不同于明文长度，延后在加密后由外层响应写入实际长度
        }

        override fun setHeader(name: String, value: String?) {
            if (!name.equals(HttpHeaders.CONTENT_LENGTH, ignoreCase = true)) {
                super.setHeader(name, value)
            }
        }

        override fun addHeader(name: String, value: String?) {
            if (!name.equals(HttpHeaders.CONTENT_LENGTH, ignoreCase = true)) {
                super.addHeader(name, value)
            }
        }

        override fun setIntHeader(name: String, value: Int) {
            if (!name.equals(HttpHeaders.CONTENT_LENGTH, ignoreCase = true)) {
                super.setIntHeader(name, value)
            }
        }

        override fun addIntHeader(name: String, value: Int) {
            if (!name.equals(HttpHeaders.CONTENT_LENGTH, ignoreCase = true)) {
                super.addIntHeader(name, value)
            }
        }

        override fun flushBuffer() {
            printWriter?.flush()
            servletOutputStream?.flush()
        }

        override fun resetBuffer() {
            buffer.reset()
        }

        override fun reset() {
            buffer.reset()
            servletOutputStream = null
            printWriter = null
            super.reset()
        }

        fun toByteArray(): ByteArray {
            printWriter?.flush()
            servletOutputStream?.flush()
            return buffer.toByteArray()
        }
    }
}
