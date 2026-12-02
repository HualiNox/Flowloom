package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.dto.response.AddAgentRegistrationResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatus
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatusResponse
import com.mewrix.flowloom.core.agent.entity.AgentRegistration
import com.mewrix.flowloom.core.agent.mapper.AgentRegistrationMapper
import com.mewrix.flowloom.core.agent.properties.AgentProperties
import com.mewrix.flowloom.core.bootstrap.instance.InstanceService
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant

/**
 * Agent 注册与管理核心服务。
 * 数据库中仅保存临时注册 token 的 SHA-256 哈希值，不在服务端持久化明文 token。
 *
 * @param agentRegistrationMapper 注册 token 表 Mapper
 * @param instanceService 实例信息服务，用于读取当前实例对外访问 URL
 * @param agentProperties Agent 相关配置项
 */
@Service
class AgentService(
    private val agentRegistrationMapper: AgentRegistrationMapper,
    private val instanceService: InstanceService,
    private val agentProperties: AgentProperties
) {
    companion object {
        private const val TOKEN_BYTES = 32
        private const val MAX_TOKEN_LENGTH = 128
    }

    private val secureRandom = SecureRandom()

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
     * 查询临时注册 token 的当前状态，供前端轮询使用。
     * 格式非法或不存在的 token 统一返回 [AgentErrorCode.INVALID_REGISTRATION_TOKEN]。
     *
     * @param token 待查询的临时注册明文 token
     * @return 有效 token 返回对应状态，非法或不存在返回错误码
     */
    fun getRegistrationStatus(token: String): Result<AgentRegistrationStatusResponse> {
        if (!isValidTokenFormat(token)) {
            return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        }

        val record = agentRegistrationMapper.findStatusByTokenHash(hashToken(token))
            ?: return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)

        val status = when {
            record.used -> AgentRegistrationStatus.USED
            record.expiredAt?.let { !it.isAfter(Instant.now()) } ?: true -> AgentRegistrationStatus.EXPIRED
            else -> AgentRegistrationStatus.PENDING
        }
        return Result.success(AgentRegistrationStatusResponse(status))
    }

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
     * 使用密码学安全随机数生成 URL 安全的临时注册 token。
     *
     * @return 43 字符的 Base64URL 编码随机串
     */
    private fun generateToken(): String =
        EncodingSupport.encodeBase64Url(ByteArray(TOKEN_BYTES).also(secureRandom::nextBytes))
}
