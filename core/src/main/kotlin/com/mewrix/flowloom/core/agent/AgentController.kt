package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.dto.request.AgentHeartbeatRequest
import com.mewrix.flowloom.core.agent.dto.request.ConfirmAgentRequest
import com.mewrix.flowloom.core.agent.dto.request.RegisterAgentRequest
import com.mewrix.flowloom.core.agent.dto.request.UpdateAgentMetadataRequest
import com.mewrix.flowloom.core.agent.dto.response.AddAgentRegistrationResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentHeartbeatResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentListResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatusResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentResponse
import com.mewrix.flowloom.core.agent.dto.response.ConfirmAgentResponse
import com.mewrix.flowloom.core.agent.dto.response.RegisterAgentResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper

/**
 * Agent 注册与管理接口控制器。
 *
 * @param agentService Agent 注册与管理服务
 * @param apiResponseFactory 统一响应包装工厂
 * @param objectMapper JSON 映射器，用于解析保留原始签名字节流的确认请求体
 */
@RestController
@RequestMapping("/api/v1/agent")
class AgentController(
    private val agentService: AgentService,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) {
    companion object {
        const val HEADER_EPHEMERAL_PUBKEY = "X-Ephemeral-Pubkey"
        const val HEADER_TIMESTAMP = "X-Timestamp"
        const val HEADER_NONCE = "X-Nonce"
        const val HEADER_SERVER_PUBKEY = "X-Server-Pubkey"
        const val HEADER_AGENT_ID = "X-Agent-Id"
        const val HEADER_SIGNATURE = "X-Signature"
    }

    /**
     * 创建新的 Agent 临时注册 token，并返回该 token 与当前实例记录的对外 URL。
     *
     * @return 包含 `token` 与 `url` 的标准响应
     */
    @PostMapping("/add")
    fun add(): ApiResponse<AddAgentRegistrationResponse> =
        apiResponseFactory.success(agentService.createRegistration())

    /**
     * Agent 注册握手接口：校验临时注册 token、请求时间戳、Nonce、客户端临时 X25519 公钥与 Ed25519 身份公钥，
     * 返回加密后的随机挑战串，并在响应头返回服务端临时公钥与 AES-GCM Nonce。
     *
     * @param ephemeralPubKeyHeader 请求头 `X-Ephemeral-Pubkey`（Base64URL 编码的 32 字节 X25519 公钥）
     * @param timestampHeader 请求头 `X-Timestamp`（Unix 秒级时间戳）
     * @param nonceHeader 请求头 `X-Nonce`（Base64URL 编码的防重放 Nonce）
     * @param body 包含注册 `token` 与 `ed25519PublicKey` 的请求体
     * @return 含 `requestId` 与 AES-256-GCM 密文的响应，及 `X-Server-Pubkey`、`X-Nonce` 响应头
     */
    @PostMapping("/register")
    fun register(
        @RequestHeader(HEADER_EPHEMERAL_PUBKEY, required = false) ephemeralPubKeyHeader: String?,
        @RequestHeader(HEADER_TIMESTAMP, required = false) timestampHeader: String?,
        @RequestHeader(HEADER_NONCE, required = false) nonceHeader: String?,
        @RequestBody body: RegisterAgentRequest
    ): ResponseEntity<ApiResponse<RegisterAgentResponse>> {
        val result = agentService.register(ephemeralPubKeyHeader, timestampHeader, nonceHeader, body)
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
     * Agent 注册确认接口：校验请求头 `X-Agent-Id`（Ed25519 公钥）、`X-Timestamp`、`X-Signature`（对原始请求体签名）
     * 以及请求体中解密后的明文挑战串，确认通过后返回 Agent 唯一标识。
     *
     * @param agentIdHeader 请求头 `X-Agent-Id`（Base64URL 编码的 32 字节 Ed25519 公钥）
     * @param timestampHeader 请求头 `X-Timestamp`（Unix 秒级时间戳）
     * @param signatureHeader 请求头 `X-Signature`（Base64URL 编码的 64 字节 Ed25519 签名）
     * @param rawBody 未经过重新序列化的原始请求体字节流
     * @return 含 `agentId` 的确认成功响应；校验失败返回 400 业务错误码
     */
    @PostMapping("/register/confirm")
    fun confirmRegister(
        @RequestHeader(HEADER_AGENT_ID, required = false) agentIdHeader: String?,
        @RequestHeader(HEADER_TIMESTAMP, required = false) timestampHeader: String?,
        @RequestHeader(HEADER_SIGNATURE, required = false) signatureHeader: String?,
        @RequestBody(required = false) rawBody: ByteArray?
    ): ResponseEntity<ApiResponse<ConfirmAgentResponse>> {
        if (rawBody == null || rawBody.isEmpty()) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(CommonErrorCode.BAD_REQUEST))
        }

        val request = try {
            objectMapper.readValue(rawBody, ConfirmAgentRequest::class.java)
        } catch (_: JacksonException) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(CommonErrorCode.BAD_REQUEST))
        }

        val result = agentService.confirmRegister(agentIdHeader, timestampHeader, signatureHeader, rawBody, request)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest().body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * Agent 心跳接口：校验请求头 `X-Agent-Id`、`X-Timestamp`、`X-Signature`（对原始请求体签名）
     * 以及请求体携带的设备指纹；若设备指纹与服务端记录不一致，返回 409 与错误码 `FINGERPRINT_MISMATCH` 要求更新设备信息。
     *
     * @param agentIdHeader 请求头 `X-Agent-Id`（Base64URL 编码的 32 字节 Ed25519 公钥）
     * @param timestampHeader 请求头 `X-Timestamp`（Unix 秒级时间戳）
     * @param signatureHeader 请求头 `X-Signature`（Base64URL 编码的 64 字节 Ed25519 签名）
     * @param rawBody 未经过重新序列化的原始请求体字节流
     * @return 心跳成功返回 `agentId` 与 `lastHeartbeatAt`；指纹不一致返回 409 `FINGERPRINT_MISMATCH`，设备不存在返回 404
     */
    @PostMapping("/heartbeat")
    fun heartbeat(
        @RequestHeader(HEADER_AGENT_ID, required = false) agentIdHeader: String?,
        @RequestHeader(HEADER_TIMESTAMP, required = false) timestampHeader: String?,
        @RequestHeader(HEADER_SIGNATURE, required = false) signatureHeader: String?,
        @RequestBody(required = false) rawBody: ByteArray?
    ): ResponseEntity<ApiResponse<AgentHeartbeatResponse>> {
        if (rawBody == null || rawBody.isEmpty()) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(CommonErrorCode.BAD_REQUEST))
        }

        val request = try {
            objectMapper.readValue(rawBody, AgentHeartbeatRequest::class.java)
        } catch (_: JacksonException) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(CommonErrorCode.BAD_REQUEST))
        }

        val result = agentService.heartbeat(agentIdHeader, timestampHeader, signatureHeader, rawBody, request)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * Agent 设备信息更新接口：校验请求头 `X-Agent-Id`、`X-Timestamp`、`X-Signature`（对原始请求体签名），
     * 更新设备主机名、标签、软件版本、操作系统与架构，并重新计算设备指纹与刷新心跳时间。
     *
     * @param agentIdHeader 请求头 `X-Agent-Id`（Base64URL 编码的 32 字节 Ed25519 公钥）
     * @param timestampHeader 请求头 `X-Timestamp`（Unix 秒级时间戳）
     * @param signatureHeader 请求头 `X-Signature`（Base64URL 编码的 64 字节 Ed25519 签名）
     * @param rawBody 未经过重新序列化的原始请求体字节流
     * @return 更新成功返回最新 [AgentResponse]；设备不存在返回 404，其他校验失败返回 400
     */
    @PutMapping("/metadata")
    fun updateMetadata(
        @RequestHeader(HEADER_AGENT_ID, required = false) agentIdHeader: String?,
        @RequestHeader(HEADER_TIMESTAMP, required = false) timestampHeader: String?,
        @RequestHeader(HEADER_SIGNATURE, required = false) signatureHeader: String?,
        @RequestBody(required = false) rawBody: ByteArray?
    ): ResponseEntity<ApiResponse<AgentResponse>> {
        if (rawBody == null || rawBody.isEmpty()) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(CommonErrorCode.BAD_REQUEST))
        }

        val request = try {
            objectMapper.readValue(rawBody, UpdateAgentMetadataRequest::class.java)
        } catch (_: JacksonException) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(CommonErrorCode.BAD_REQUEST))
        }

        val result = agentService.updateMetadata(agentIdHeader, timestampHeader, signatureHeader, rawBody, request)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 查询临时注册 token 状态，供前端轮询使用，禁止缓存。
     * 若 token 已被使用，服务端会原子删除当前注册记录并返回 `USED` 与 `agentId` 交由前端跳转设备详情页。
     * 非法、不存在或已被消费移除的 token 统一返回业务错误码（不附带错误消息）。
     *
     * @param token 临时注册 token
     * @return 有效 token 返回 `status`（已使用时附带 `agentId`）；非法或已移除 token 返回 400 业务错误码
     */
    @GetMapping("/register/add/{token}/status")
    fun getRegistrationStatus(
        @PathVariable token: String
    ): ResponseEntity<ApiResponse<AgentRegistrationStatusResponse>> {
        val result = agentService.getRegistrationStatus(token)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest().body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 查询所有已注册的 Agent 列表（受管理员会话保护，禁止缓存）。
     *
     * @return 包含已注册 Agent 列表的标准响应
     */
    @GetMapping
    fun listAgents(): ResponseEntity<ApiResponse<AgentListResponse>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(agentService.listAgents()))

    /**
     * 按唯一标识查询单个已注册 Agent 详情（受管理员会话保护，禁止缓存）。
     *
     * @param agentId Agent 唯一标识
     * @return 成功返回 Agent 详情；格式非法返回 400，不存在返回 404
     */
    @GetMapping("/{agentId}")
    fun getAgent(
        @PathVariable agentId: String
    ): ResponseEntity<ApiResponse<AgentResponse>> {
        val result = agentService.getAgent(agentId)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 删除指定已注册 Agent（受管理员会话保护）。
     *
     * @param agentId 待删除的 Agent 唯一标识
     * @return 删除成功返回空成功响应；格式非法返回 400，不存在返回 404
     */
    @DeleteMapping("/{agentId}")
    fun deleteAgent(
        @PathVariable agentId: String
    ): ResponseEntity<ApiResponse<Unit>> {
        val result = agentService.deleteAgent(agentId)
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
