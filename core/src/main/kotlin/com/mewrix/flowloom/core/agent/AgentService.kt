package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.agent.dto.RegisterAgentPayload
import com.mewrix.flowloom.core.agent.dto.request.AgentHeartbeatRequest
import com.mewrix.flowloom.core.agent.dto.request.AgentSnapshotRequest
import com.mewrix.flowloom.core.agent.dto.request.ConfirmAgentRequest
import com.mewrix.flowloom.core.agent.dto.request.RegisterAgentRequest
import com.mewrix.flowloom.core.agent.dto.request.UpdateAgentMetadataRequest
import com.mewrix.flowloom.core.agent.dto.response.AddAgentRegistrationResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentHeartbeatResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentListResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatus
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatusResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentSnapshotResponse
import com.mewrix.flowloom.core.agent.dto.response.ConfirmAgentResponse
import com.mewrix.flowloom.core.agent.dto.response.DefaultAgentResponse
import com.mewrix.flowloom.core.agent.dto.response.RegisterAgentResponse
import com.mewrix.flowloom.core.agent.entity.Agent
import com.mewrix.flowloom.core.agent.entity.AgentRegistration
import com.mewrix.flowloom.core.agent.entity.AgentSnapshot
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.agent.mapper.AgentRegistrationMapper
import com.mewrix.flowloom.core.agent.mapper.AgentSnapshotMapper
import com.mewrix.flowloom.core.agent.properties.AgentProperties
import com.mewrix.flowloom.core.agent.ws.AgentWsRegistry
import com.mewrix.flowloom.core.bootstrap.instance.InstanceService
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Agent 注册与管理核心服务。
 * 数据库 `agent_registration` 表保存临时注册 token 的 SHA-256 哈希及当前待确认的握手挑战状态（`agent_id`、`challenge`），
 * 不在服务端持久化明文 token，确认完成后核销记录并清空临时挑战字段。
 *
 * @param agentMapper 已注册 Agent 表 Mapper
 * @param agentRegistrationMapper 注册 token 表 Mapper
 * @param agentSnapshotMapper Agent 系统状态快照表 Mapper
 * @param instanceService 实例信息服务，用于读取当前实例对外访问 URL
 * @param agentProperties Agent 相关配置项
 * @param agentChallengeCrypto Agent 握手密钥协商、挑战加密与 Ed25519 验签组件
 * @param agentWsRegistry Agent WebSocket 活跃连接注册表
 */
@Service
class AgentService(
    private val agentMapper: AgentMapper,
    private val agentRegistrationMapper: AgentRegistrationMapper,
    private val agentSnapshotMapper: AgentSnapshotMapper,
    private val instanceService: InstanceService,
    private val agentProperties: AgentProperties,
    private val agentChallengeCrypto: AgentChallengeCrypto,
    private val agentWsRegistry: AgentWsRegistry
) {
    companion object {
        private const val TOKEN_BYTES = 32
        private const val MAX_TOKEN_LENGTH = 128
        private const val MAX_AGENT_ID_LENGTH = 64
        private const val MIN_REQUEST_NONCE_BYTES = 8
        private const val MAX_REQUEST_NONCE_BYTES = 64
        private const val MAX_HOSTNAME_LENGTH = 255
        private const val MAX_TAG_LENGTH = 128
        private const val MAX_AGENT_VERSION_LENGTH = 64
        private const val MAX_OS_LENGTH = 64
        private const val MAX_ARCH_LENGTH = 64
        private const val FINGERPRINT_HEX_LENGTH = 64
    }

    private val log = LoggerFactory.getLogger(AgentService::class.java)
    private val secureRandom = SecureRandom()

    /** `/register` 与 `/ws` 握手请求头 `X-Nonce` 短期防重放缓存，key 为规范化 Base64URL Nonce，value 为过期时间 */
    private val seenNonces = ConcurrentHashMap<String, Instant>()

    /**
     * 校验 WebSocket 握手请求的时间戳与 `X-Nonce` 并原子消费防重放 Nonce。
     *
     * @param timestampHeader 请求头 `X-Timestamp`
     * @param nonceHeader 请求头 `X-Nonce`
     * @return 校验通过返回 null；失败返回对应的 [ErrorCode]
     */
    fun validateAndConsumeWsHandshakeNonce(
        timestampHeader: String?,
        nonceHeader: String?
    ): ErrorCode? {
        val now = Instant.now()
        val requestTimestamp = parseValidTimestamp(timestampHeader, now)
            ?: return AgentErrorCode.INVALID_REQUEST_TIMESTAMP
        val requestNonceKey = parseRequestNonceKey(nonceHeader)
            ?: return AgentErrorCode.INVALID_REQUEST_NONCE
        if (!consumeRequestNonce("ws:$requestNonceKey", requestTimestamp, now)) {
            return AgentErrorCode.INVALID_REQUEST_NONCE
        }
        return null
    }

    /**
     * 生成一次性临时注册 token，将其 SHA-256 哈希写入 `agent_registration` 表，同时返回明文 token 与实例对外访问 URL。
     *
     * @return 包含随机明文 `token` 与实例 `url` 的 [AddAgentRegistrationResponse]
     * @throws IllegalStateException 实例 URL 尚未配置时抛出，由全局异常处理器兜底
     */
    fun createRegistration(): AddAgentRegistrationResponse {
        val instanceUrl = instanceService.snapshot().url
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("Instance URL is not configured")

        val token = generateToken()
        val now = Instant.now()
        val expiredAt = now.plus(agentProperties.registrationTtl)
        val registration = AgentRegistration(
            tokenHash = hashToken(token),
            used = false,
            createdAt = now,
            expiredAt = expiredAt
        )

        agentRegistrationMapper.insert(registration)
        return AddAgentRegistrationResponse(
            token = token,
            url = instanceUrl
        )
    }

    /**
     * 校验注册请求头（`X-Agent-Id`、`X-Ephemeral-Pubkey`、`X-Timestamp`、`X-Nonce`）与临时注册 token，
     * 派生服务端临时 X25519 密钥对与 AES-256-GCM 密钥，并将 `agent_id` 与明文挑战写入 `agent_registration` 表。
     *
     * @param agentIdHeader 请求头 `X-Agent-Id`（Base64URL 编码的 32 字节 Ed25519 身份公钥）
     * @param ephemeralPubKeyHeader 请求头 `X-Ephemeral-Pubkey`（Base64URL 编码的 32 字节 X25519 公钥）
     * @param timestampHeader 请求头 `X-Timestamp`（Unix 秒级时间戳）
     * @param nonceHeader 请求头 `X-Nonce`（Base64URL 编码的随机 Nonce）
     * @param request 包含明文 `token` 的请求体
     * @return 成功时返回 [RegisterAgentPayload]；校验失败返回对应业务错误码
     */
    @Transactional
    fun register(
        agentIdHeader: String?,
        ephemeralPubKeyHeader: String?,
        timestampHeader: String?,
        nonceHeader: String?,
        request: RegisterAgentRequest
    ): Result<RegisterAgentPayload> {
        val now = Instant.now()
        val requestTimestamp = parseValidTimestamp(timestampHeader, now)
            ?: return Result.error(AgentErrorCode.INVALID_REQUEST_TIMESTAMP)

        val requestNonceKey = parseRequestNonceKey(nonceHeader)
            ?: return Result.error(AgentErrorCode.INVALID_REQUEST_NONCE)

        val token = request.token
        if (!isValidTokenFormat(token)) {
            return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        }

        val tokenHash = hashToken(token)
        val record = agentRegistrationMapper.findStatusByTokenHash(tokenHash)
            ?: return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        val expiredAt = record.expiredAt
        if (record.used || expiredAt == null || !expiredAt.isAfter(now)) {
            return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        }

        val clientEphemeralPubKey = agentChallengeCrypto.parseX25519PublicKey(ephemeralPubKeyHeader)
            ?: return Result.error(AgentErrorCode.INVALID_PUBLIC_KEY)
        val ed25519PublicKey = agentChallengeCrypto.parseEd25519PublicKey(agentIdHeader)
            ?: return Result.error(AgentErrorCode.INVALID_PUBLIC_KEY)

        if (!consumeRequestNonce(requestNonceKey, requestTimestamp, now)) {
            return Result.error(AgentErrorCode.INVALID_REQUEST_NONCE)
        }

        val challenge = generateToken()
        val encrypted = agentChallengeCrypto.encryptChallenge(
            clientEphemeralPubKey = clientEphemeralPubKey,
            plaintext = challenge.toByteArray(Charsets.UTF_8)
        ) ?: return Result.error(AgentErrorCode.INVALID_PUBLIC_KEY)

        val agentKeyId = EncodingSupport.encodeBase64Url(ed25519PublicKey)
        if (agentRegistrationMapper.bindChallenge(tokenHash, agentKeyId, challenge, now) == 0) {
            return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        }
        agentRegistrationMapper.clearPendingByAgentId(agentKeyId, tokenHash)

        return Result.success(
            RegisterAgentPayload(
                serverPubKey = encrypted.serverPubKey,
                nonce = encrypted.nonce,
                body = RegisterAgentResponse(
                    challenge = encrypted.ciphertext
                )
            )
        )
    }

    /**
     * 校验 `/register/confirm` 解密后的明文挑战串以及设备元数据字段，
     * 核销关联的 `agent_registration` 记录（清空 `challenge` 并保留 `agent_id` 供前端轮询消费），
     * 同时计算设备组合指纹并持久化或覆盖更新 Agent 记录；若为当前实例首个注册设备，则自动设为默认执行 Agent。
     *
     * @param agentId 经鉴权过滤器校验并规范化后的 Agent 唯一标识
     * @param request 解析后的请求体，包含解密后的 `challenge` 及设备元数据字段
     * @return 成功返回包含 `agentId` 的 [ConfirmAgentResponse]；校验失败返回对应业务错误码
     */
    @Transactional
    fun confirmRegister(
        agentId: String,
        request: ConfirmAgentRequest
    ): Result<ConfirmAgentResponse> {
        val now = Instant.now()
        val pending = agentRegistrationMapper.findPendingChallengeByAgentId(agentId)
        val pendingChallenge = pending?.challenge
        val expiredAt = pending?.expiredAt
        if (pending == null || pendingChallenge == null || expiredAt == null || !expiredAt.isAfter(now)) {
            return Result.error(AgentErrorCode.INVALID_CHALLENGE)
        }

        val challengeMatched = MessageDigest.isEqual(
            pendingChallenge.toByteArray(Charsets.UTF_8),
            request.challenge.toByteArray(Charsets.UTF_8)
        )
        if (!challengeMatched) {
            return Result.error(AgentErrorCode.INVALID_CHALLENGE)
        }

        if (!isValidMetadataFields(request.hostname, request.tag, request.agentVersion, request.os, request.arch)) {
            return Result.error(CommonErrorCode.BAD_REQUEST)
        }

        val hostname = normalizeOptionalMetadata(request.hostname)
        val tag = normalizeOptionalMetadata(request.tag)
        val agentVersion = normalizeOptionalMetadata(request.agentVersion)
        val os = normalizeOptionalMetadata(request.os)
        val arch = normalizeOptionalMetadata(request.arch)
        val fingerprint = computeDeviceFingerprint(
            hostname = hostname,
            tag = tag,
            agentVersion = agentVersion,
            os = os,
            arch = arch
        )

        val updated = agentRegistrationMapper.markAsUsedAndClearChallenge(
            tokenHash = pending.tokenHash,
            agentId = agentId,
            challenge = pendingChallenge,
            usedAt = now
        )
        if (updated == 0) {
            return Result.error(AgentErrorCode.INVALID_CHALLENGE)
        }

        val isFirstAgent = agentMapper.countAll() == 0L
        agentMapper.upsert(
            Agent(
                id = agentId,
                hostname = hostname,
                tag = tag,
                agentVersion = agentVersion,
                os = os,
                arch = arch,
                fingerprint = fingerprint,
                createdAt = now,
                updatedAt = now
            )
        )
        if (isFirstAgent) {
            agentMapper.markAsDefault(agentId)
        }
        return Result.success(ConfirmAgentResponse(agentId = agentId))
    }

    /**
     * 处理已注册 Agent 上报的心跳请求：校验系统状态快照与设备指纹；
     * 若指纹与服务端记录不一致，返回 [AgentErrorCode.FINGERPRINT_MISMATCH] 要求 Agent 更新设备信息；
     * 一致则刷新 `last_heartbeat_at` 并覆盖更新 `agent_snapshot` 快照表。
     *
     * @param agentId 经鉴权过滤器校验并规范化后的 Agent 唯一标识
     * @param request 解析后的心跳请求体，包含设备当前计算的 `fingerprint` 与系统状态 `snapshot`
     * @return 成功返回 [AgentHeartbeatResponse]；指纹不一致返回 [AgentErrorCode.FINGERPRINT_MISMATCH]，其他校验失败返回对应业务错误码
     */
    @Transactional
    fun heartbeat(
        agentId: String,
        request: AgentHeartbeatRequest
    ): Result<AgentHeartbeatResponse> {
        val now = Instant.now()
        val normalizedFingerprint = normalizeFingerprint(request.fingerprint)
            ?: return Result.error(CommonErrorCode.BAD_REQUEST)
        if (!isValidSnapshot(request.snapshot)) {
            return Result.error(CommonErrorCode.BAD_REQUEST)
        }

        val agent = agentMapper.findById(agentId)
            ?: return Result.error(AgentErrorCode.AGENT_NOT_FOUND)

        val storedFingerprint = agent.fingerprint?.trim()?.lowercase()
        val matched = storedFingerprint != null && MessageDigest.isEqual(
            storedFingerprint.toByteArray(Charsets.UTF_8),
            normalizedFingerprint.toByteArray(Charsets.UTF_8)
        )
        if (!matched) {
            return Result.error(AgentErrorCode.FINGERPRINT_MISMATCH)
        }

        if (agentMapper.updateLastHeartbeatAt(agentId, now) == 0) {
            return Result.error(AgentErrorCode.AGENT_NOT_FOUND)
        }

        agentSnapshotMapper.upsert(
            AgentSnapshot(
                agentId = agentId,
                cpuUsagePercent = request.snapshot.cpuUsagePercent,
                memoryTotalBytes = request.snapshot.memoryTotalBytes,
                memoryUsedBytes = request.snapshot.memoryUsedBytes,
                diskTotalBytes = request.snapshot.diskTotalBytes,
                diskUsedBytes = request.snapshot.diskUsedBytes,
                processCount = request.snapshot.processCount,
                networkRxBytes = request.snapshot.networkRxBytes,
                networkTxBytes = request.snapshot.networkTxBytes,
                networkRxRateBps = request.snapshot.networkRxRateBps,
                networkTxRateBps = request.snapshot.networkTxRateBps,
                updatedAt = now
            )
        )

        return Result.success(AgentHeartbeatResponse(agentId = agentId, lastHeartbeatAt = now))
    }

    /**
     * 更新已注册 Agent 的设备元数据并重新计算设备指纹（通常在心跳返回 [AgentErrorCode.FINGERPRINT_MISMATCH] 后由 Agent 调用）。
     *
     * @param agentId 经鉴权过滤器校验并规范化后的 Agent 唯一标识
     * @param request 包含最新设备不变量与元数据的请求体
     * @return 更新成功返回最新 [AgentResponse]；校验失败或设备不存在返回对应业务错误码
     */
    @Transactional
    fun updateMetadata(
        agentId: String,
        request: UpdateAgentMetadataRequest
    ): Result<AgentResponse> {
        val now = Instant.now()
        if (!isValidMetadataFields(request.hostname, request.tag, request.agentVersion, request.os, request.arch)) {
            return Result.error(CommonErrorCode.BAD_REQUEST)
        }

        val existing = agentMapper.findById(agentId)
            ?: return Result.error(AgentErrorCode.AGENT_NOT_FOUND)

        val hostname = normalizeOptionalMetadata(request.hostname)
        val tag = normalizeOptionalMetadata(request.tag)
        val agentVersion = normalizeOptionalMetadata(request.agentVersion)
        val os = normalizeOptionalMetadata(request.os)
        val arch = normalizeOptionalMetadata(request.arch)
        val fingerprint = computeDeviceFingerprint(
            hostname = hostname,
            tag = tag,
            agentVersion = agentVersion,
            os = os,
            arch = arch
        )

        val updatedAgent = existing.copy(
            hostname = hostname,
            tag = tag,
            agentVersion = agentVersion,
            os = os,
            arch = arch,
            fingerprint = fingerprint,
            updatedAt = now,
            lastHeartbeatAt = now
        )
        if (agentMapper.updateMetadata(updatedAgent) == 0) {
            return Result.error(AgentErrorCode.AGENT_NOT_FOUND)
        }

        val snapshot = agentSnapshotMapper.findByAgentId(agentId)
        return Result.success(updatedAgent.toResponse(snapshot, now))
    }

    /**
     * 查询临时注册 token 的当前状态，供前端轮询使用。
     * 若注册码已被使用（`used = true`），则原子删除当前注册记录并返回关联的 `agentId` 交由前端跳转设备详情页；
     * 格式非法、不存在或已被并发消费移除的 token 统一返回 [AgentErrorCode.INVALID_REGISTRATION_TOKEN]。
     *
     * @param token 待查询的临时注册明文 token
     * @return 有效 token 返回对应状态（已使用时附带 `agentId`），非法或不存在返回错误码
     */
    @Transactional
    fun getRegistrationStatus(token: String): Result<AgentRegistrationStatusResponse> {
        if (!isValidTokenFormat(token)) {
            return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        }

        val tokenHash = hashToken(token)
        val record = agentRegistrationMapper.findStatusByTokenHash(tokenHash)
            ?: return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)

        if (record.used) {
            val agentId = record.agentId
            if (agentId == null || agentRegistrationMapper.deleteUsedByTokenHash(tokenHash) == 0) {
                return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
            }
            return Result.success(
                AgentRegistrationStatusResponse(
                    status = AgentRegistrationStatus.USED,
                    agentId = agentId
                )
            )
        }

        val status = if (record.expiredAt?.let { !it.isAfter(Instant.now()) } ?: true) {
            AgentRegistrationStatus.EXPIRED
        } else {
            AgentRegistrationStatus.PENDING
        }
        return Result.success(AgentRegistrationStatusResponse(status))
    }

    /**
     * 查询所有已注册的 Agent 列表，默认执行设备优先、其余按注册时间倒序排列并附带最新系统状态快照。
     *
     * @return 包含已注册 Agent 列表与当前默认执行设备 ID 的 [AgentListResponse]
     */
    fun listAgents(): AgentListResponse {
        val now = Instant.now()
        val snapshotsByAgentId = agentSnapshotMapper.findAll().associateBy { it.agentId }
        val agents = agentMapper.findAll().map { it.toResponse(snapshotsByAgentId[it.id], now) }
        return AgentListResponse(
            agents = agents,
            defaultAgentId = agents.firstOrNull { it.isDefault }?.id
        )
    }

    /**
     * 按唯一标识查询单个已注册 Agent 详情（包含最新系统状态快照）。
     *
     * @param agentId Agent 唯一标识（Base64URL 编码的 32 字节 Ed25519 公钥）
     * @return 成功返回 [AgentResponse]；格式非法或不存在返回对应业务错误码
     */
    fun getAgent(agentId: String): Result<AgentResponse> {
        if (!isValidAgentIdFormat(agentId)) {
            return Result.error(AgentErrorCode.INVALID_AGENT_ID)
        }

        val agent = agentMapper.findById(agentId)
            ?: return Result.error(AgentErrorCode.AGENT_NOT_FOUND)

        val now = Instant.now()
        val snapshot = agentSnapshotMapper.findByAgentId(agentId)
        return Result.success(agent.toResponse(snapshot, now))
    }

    /**
     * 查询当前配置的默认执行 Agent；未配置时返回字段均为 null 的 [DefaultAgentResponse]。
     *
     * @return 当前默认执行 Agent 响应数据
     */
    fun getDefaultAgent(): DefaultAgentResponse {
        val defaultAgent = agentMapper.findDefault() ?: return DefaultAgentResponse()
        val now = Instant.now()
        val snapshot = agentSnapshotMapper.findByAgentId(defaultAgent.id)
        val response = defaultAgent.toResponse(snapshot, now)
        return DefaultAgentResponse(
            agentId = response.id,
            agent = response
        )
    }

    /**
     * 解析执行目标 Agent：当调用方显式提供 `agentId` 时解析对应设备；
     * 未提供或为空白字符串时自动回退至当前配置的默认执行 Agent。
     *
     * @param agentId 可选目标 Agent 唯一标识
     * @return 成功返回目标 [AgentResponse]；未配置默认执行 Agent 时返回 [AgentErrorCode.DEFAULT_AGENT_NOT_CONFIGURED]
     */
    fun resolveExecutionAgent(agentId: String? = null): Result<AgentResponse> {
        val normalizedId = agentId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedId != null) {
            return getAgent(normalizedId)
        }

        val defaultAgent = agentMapper.findDefault()
            ?: return Result.error(AgentErrorCode.DEFAULT_AGENT_NOT_CONFIGURED)

        val now = Instant.now()
        val snapshot = agentSnapshotMapper.findByAgentId(defaultAgent.id)
        return Result.success(defaultAgent.toResponse(snapshot, now))
    }

    /**
     * 设置或清除默认执行 Agent。当 [agentId] 为 null 或空白字符串时清除当前默认执行 Agent；
     * 否则校验设备存在并原子切换默认标记。
     *
     * @param agentId 目标 Agent 唯一标识，或 null/空白以清除默认设置
     * @return 成功返回最新 [DefaultAgentResponse]；ID 非法或目标设备不存在返回对应业务错误码
     */
    @Transactional
    fun setDefaultAgent(agentId: String?): Result<DefaultAgentResponse> {
        val normalizedId = agentId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedId == null) {
            agentMapper.clearDefault()
            return Result.success(DefaultAgentResponse())
        }

        if (!isValidAgentIdFormat(normalizedId)) {
            return Result.error(AgentErrorCode.INVALID_AGENT_ID)
        }

        val target = agentMapper.findById(normalizedId)
            ?: return Result.error(AgentErrorCode.AGENT_NOT_FOUND)

        if (!target.defaultAgent) {
            agentMapper.clearDefault()
            if (agentMapper.markAsDefault(normalizedId) == 0) {
                return Result.error(AgentErrorCode.AGENT_NOT_FOUND)
            }
        }

        val now = Instant.now()
        val snapshot = agentSnapshotMapper.findByAgentId(normalizedId)
        val response = target.copy(defaultAgent = true).toResponse(snapshot, now)
        return Result.success(
            DefaultAgentResponse(
                agentId = response.id,
                agent = response
            )
        )
    }

    /**
     * 清除当前默认执行 Agent 设置。
     *
     * @return 空成功结果
     */
    @Transactional
    fun clearDefaultAgent(): Result<Unit> {
        agentMapper.clearDefault()
        return Result.success()
    }

    /**
     * 删除指定已注册 Agent，并清理其尚未核销的待确认挑战绑定及活跃 WS 会话。
     *
     * @param agentId 待删除的 Agent 唯一标识
     * @return 删除成功返回空成功结果；格式非法或不存在返回对应业务错误码
     */
    @Transactional
    fun deleteAgent(agentId: String): Result<Unit> {
        if (!isValidAgentIdFormat(agentId)) {
            return Result.error(AgentErrorCode.INVALID_AGENT_ID)
        }

        if (agentMapper.deleteById(agentId) == 0) {
            return Result.error(AgentErrorCode.AGENT_NOT_FOUND)
        }

        agentRegistrationMapper.clearAllPendingByAgentId(agentId)
        agentWsRegistry.closeForDeletedAgent(agentId)
        return Result.success()
    }

    /** 定时清理已过期的内存请求 Nonce 记录。 */
    @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.MINUTES)
    fun cleanUpExpiredState() {
        val now = Instant.now()
        val noncesBefore = seenNonces.size
        seenNonces.values.removeIf { !it.isAfter(now) }
        val removedNonces = noncesBefore - seenNonces.size

        if (removedNonces > 0) {
            log.debug("Cleaned up {} expired request nonce(s)", removedNonces)
        }
    }

    /**
     * 基于设备组合信息（`hostname`、`tag`、`agentVersion`、`os`、`arch`）计算规范化 SHA-256 指纹。
     * 字段按固定顺序编码：`fieldName || 0x00 || (0x00 | 0x01 || u32be(len) || utf8(value))`。
     */
    fun computeDeviceFingerprint(
        hostname: String?,
        tag: String?,
        agentVersion: String?,
        os: String?,
        arch: String?
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val fields = listOf(
            "hostname" to hostname,
            "tag" to tag,
            "agentVersion" to agentVersion,
            "os" to os,
            "arch" to arch
        )
        for ((name, value) in fields) {
            digest.update(name.toByteArray(Charsets.UTF_8))
            digest.update(0)
            if (value == null) {
                digest.update(0)
            } else {
                val valueBytes = value.toByteArray(Charsets.UTF_8)
                digest.update(1)
                digest.update(
                    ByteBuffer.allocate(Int.SIZE_BYTES)
                        .putInt(valueBytes.size)
                        .array()
                )
                digest.update(valueBytes)
            }
        }
        return EncodingSupport.encodeHex(digest.digest())
    }

    private fun parseValidTimestamp(timestampHeader: String?, now: Instant): Instant? {
        val epochSeconds = timestampHeader?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull() ?: return null
        val skewSeconds = agentProperties.registerTimestampSkew.seconds
        if (abs(now.epochSecond - epochSeconds) > skewSeconds) {
            return null
        }
        return Instant.ofEpochSecond(epochSeconds)
    }

    private fun parseRequestNonceKey(nonceHeader: String?): String? {
        val decoded = agentChallengeCrypto.decodeBase64Url(nonceHeader) ?: return null
        if (decoded.size !in MIN_REQUEST_NONCE_BYTES..MAX_REQUEST_NONCE_BYTES) {
            return null
        }
        return EncodingSupport.encodeBase64Url(decoded)
    }

    private fun consumeRequestNonce(nonceKey: String, requestTimestamp: Instant, now: Instant): Boolean {
        val expiresAt = maxOf(now, requestTimestamp).plus(agentProperties.registerTimestampSkew)
        var accepted = false
        seenNonces.compute(nonceKey) { _, existingExpiry ->
            if (existingExpiry != null && existingExpiry.isAfter(now)) {
                existingExpiry
            } else {
                accepted = true
                expiresAt
            }
        }
        return accepted
    }

    private fun isValidSnapshot(snapshot: AgentSnapshotRequest): Boolean =
        snapshot.cpuUsagePercent.isFinite() &&
                snapshot.cpuUsagePercent in 0.0..100.0 &&
                snapshot.memoryTotalBytes >= 0 &&
                snapshot.memoryUsedBytes >= 0 &&
                snapshot.diskTotalBytes >= 0 &&
                snapshot.diskUsedBytes >= 0 &&
                snapshot.processCount >= 0 &&
                snapshot.networkRxBytes >= 0 &&
                snapshot.networkTxBytes >= 0 &&
                snapshot.networkRxRateBps >= 0 &&
                snapshot.networkTxRateBps >= 0

    private fun isValidMetadataFields(
        hostname: String?,
        tag: String?,
        agentVersion: String?,
        os: String?,
        arch: String?
    ): Boolean =
        isValidOptionalMetadata(hostname, MAX_HOSTNAME_LENGTH) &&
                isValidOptionalMetadata(tag, MAX_TAG_LENGTH) &&
                isValidOptionalMetadata(agentVersion, MAX_AGENT_VERSION_LENGTH) &&
                isValidOptionalMetadata(os, MAX_OS_LENGTH) &&
                isValidOptionalMetadata(arch, MAX_ARCH_LENGTH)

    private fun isValidOptionalMetadata(value: String?, maxLength: Int): Boolean {
        if (value == null) {
            return true
        }
        if (value.any { it.isISOControl() }) {
            return false
        }
        return value.trim().length <= maxLength
    }

    private fun normalizeOptionalMetadata(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    private fun normalizeFingerprint(value: String): String? {
        if (value.any { it.isISOControl() }) {
            return null
        }
        val trimmed = value.trim().lowercase()
        if (trimmed.length != FINGERPRINT_HEX_LENGTH) {
            return null
        }
        if (!trimmed.all { it in '0'..'9' || it in 'a'..'f' }) {
            return null
        }
        return trimmed
    }

    private fun Agent.toResponse(snapshot: AgentSnapshot? = null, now: Instant = Instant.now()): AgentResponse {
        val connection = agentWsRegistry.resolveConnectionState(id, lastHeartbeatAt, now)
        return AgentResponse(
            id = id,
            hostname = hostname,
            tag = tag,
            agentVersion = agentVersion,
            os = os,
            arch = arch,
            fingerprint = fingerprint,
            isDefault = defaultAgent,
            online = connection.online,
            transport = connection.transport,
            createdAt = createdAt,
            updatedAt = updatedAt,
            lastHeartbeatAt = lastHeartbeatAt,
            snapshot = snapshot?.toResponse()
        )
    }

    private fun AgentSnapshot.toResponse(): AgentSnapshotResponse =
        AgentSnapshotResponse(
            cpuUsagePercent = cpuUsagePercent,
            memoryTotalBytes = memoryTotalBytes,
            memoryUsedBytes = memoryUsedBytes,
            diskTotalBytes = diskTotalBytes,
            diskUsedBytes = diskUsedBytes,
            processCount = processCount,
            networkRxBytes = networkRxBytes,
            networkTxBytes = networkTxBytes,
            networkRxRateBps = networkRxRateBps,
            networkTxRateBps = networkTxRateBps,
            updatedAt = updatedAt
        )

    /**
     * 校验 token 基本格式，避免明显非法参数触发无效数据库查询。
     *
     * @param token 原始路径参数
     * @return 符合长度及字符限制返回 true
     */
    private fun isValidTokenFormat(token: String): Boolean =
        token.isNotEmpty() &&
                token.length <= MAX_TOKEN_LENGTH &&
                token.none { it.isWhitespace() || it.isISOControl() }

    fun isValidAgentIdFormat(agentId: String): Boolean =
        agentId.length in 1..MAX_AGENT_ID_LENGTH &&
                agentId.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

    /**
     * 计算明文注册 token 的 SHA-256 十六进制摘要，用于数据库存储与查询。
     *
     * @param token 明文注册 token
     * @return 64 位小写十六进制 SHA-256 哈希串
     */
    private fun hashToken(token: String): String =
        EncodingSupport.encodeHex(
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        )

    /**
     * 使用密码学安全随机数生成 URL 安全的临时注册 token 或随机挑战串。
     *
     * @return 43 字符的 Base64URL 编码随机串
     */
    private fun generateToken(): String =
        EncodingSupport.encodeBase64Url(ByteArray(TOKEN_BYTES).also(secureRandom::nextBytes))
}
