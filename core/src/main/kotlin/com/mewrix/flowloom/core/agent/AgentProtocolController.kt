package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.dto.request.AgentHeartbeatRequest
import com.mewrix.flowloom.core.agent.dto.request.ConfirmAgentRequest
import com.mewrix.flowloom.core.agent.dto.request.RegisterAgentRequest
import com.mewrix.flowloom.core.agent.dto.request.UpdateAgentMetadataRequest
import com.mewrix.flowloom.core.agent.dto.response.AgentHeartbeatResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentResponse
import com.mewrix.flowloom.core.agent.dto.response.ConfirmAgentResponse
import com.mewrix.flowloom.core.agent.dto.response.RegisterAgentResponse
import com.mewrix.flowloom.core.agent.filter.AgentAuthFilter
import com.mewrix.flowloom.core.auth.PublicEndpoint
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestAttribute
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Agent 节点设备协议 HTTP 接口控制器（整组在 [com.mewrix.flowloom.core.common.http.WebMvcConfig] 中排除管理员登录鉴权）：
 * - `/register`：匿名注册挑战握手；
 * - `/register/confirm`、`/heartbeat`、`/metadata`：由 [com.mewrix.flowloom.core.common.http.WebFilterConfig]
 *   按路径显式挂载 [AgentAuthFilter] 与 [com.mewrix.flowloom.core.agent.filter.AgentResponseEncryptionFilter]。
 */
@PublicEndpoint
@RestController
@RequestMapping("/api/v1/agent")
class AgentProtocolController(
    private val agentService: AgentService,
    private val apiResponseFactory: ApiResponseFactory
) {
    companion object {
        const val HEADER_EPHEMERAL_PUBKEY = "X-Ephemeral-Pubkey"
        const val HEADER_TIMESTAMP = "X-Timestamp"
        const val HEADER_NONCE = "X-Nonce"
        const val HEADER_SERVER_PUBKEY = "X-Server-Pubkey"
        const val HEADER_AGENT_ID = "X-Agent-Id"
    }

    /**
     * Agent 注册握手接口：校验临时注册 token、时间戳、Nonce、客户端临时 X25519 公钥与 `X-Agent-Id`，
     * 返回加密后的随机挑战串，并在响应头返回服务端临时公钥与 AES-GCM Nonce。
     */
    @PostMapping("/register")
    fun register(
        @RequestHeader(HEADER_AGENT_ID, required = false) agentIdHeader: String?,
        @RequestHeader(HEADER_EPHEMERAL_PUBKEY, required = false) ephemeralPubKeyHeader: String?,
        @RequestHeader(HEADER_TIMESTAMP, required = false) timestampHeader: String?,
        @RequestHeader(HEADER_NONCE, required = false) nonceHeader: String?,
        @RequestBody body: RegisterAgentRequest
    ): ResponseEntity<ApiResponse<RegisterAgentResponse>> {
        val result = agentService.register(
            agentIdHeader = agentIdHeader,
            ephemeralPubKeyHeader = ephemeralPubKeyHeader,
            timestampHeader = timestampHeader,
            nonceHeader = nonceHeader,
            request = body
        )
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest()
                .body(apiResponseFactory.error(result.errorCode, *result.args))
        }

        val payload = checkNotNull(result.data)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header(HEADER_SERVER_PUBKEY, payload.serverPubKey)
            .header(HEADER_NONCE, payload.nonce)
            .body(apiResponseFactory.success(payload.body))
    }

    /**
     * Agent 注册确认接口：由 [AgentAuthFilter] 完成请求签名鉴权，核验挑战并持久化设备记录。
     */
    @PostMapping("/register/confirm")
    fun confirmRegister(
        @RequestAttribute(AgentAuthFilter.ATTR_AGENT_ID) agentId: String,
        @RequestBody request: ConfirmAgentRequest
    ): ResponseEntity<ApiResponse<ConfirmAgentResponse>> {
        val result = agentService.confirmRegister(agentId, request)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest().body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * Agent HTTP 保底心跳接口：由 [AgentAuthFilter] 完成签名鉴权，比对指纹并更新状态快照。
     */
    @PostMapping("/heartbeat")
    fun heartbeat(
        @RequestAttribute(AgentAuthFilter.ATTR_AGENT_ID) agentId: String,
        @RequestBody request: AgentHeartbeatRequest
    ): ResponseEntity<ApiResponse<AgentHeartbeatResponse>> {
        val result = agentService.heartbeat(agentId, request)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * Agent HTTP 保底设备元数据更新接口：由 [AgentAuthFilter] 完成签名鉴权。
     */
    @PutMapping("/metadata")
    fun updateMetadata(
        @RequestAttribute(AgentAuthFilter.ATTR_AGENT_ID) agentId: String,
        @RequestBody request: UpdateAgentMetadataRequest
    ): ResponseEntity<ApiResponse<AgentResponse>> {
        val result = agentService.updateMetadata(agentId, request)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    private fun errorStatusOf(errorCode: ErrorCode): HttpStatus =
        when (errorCode) {
            AgentErrorCode.AGENT_NOT_FOUND -> HttpStatus.NOT_FOUND
            AgentErrorCode.FINGERPRINT_MISMATCH -> HttpStatus.CONFLICT
            else -> HttpStatus.BAD_REQUEST
        }
}
