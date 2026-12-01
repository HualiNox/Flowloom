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
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.time.Instant

/**
 * Agent 注册与管理核心服务。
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

    private val log = LoggerFactory.getLogger(AgentService::class.java)
    private val secureRandom = SecureRandom()

    /**
     * 生成一次性临时注册 token 并写入 `agent_registration` 表，同时返回实例对外访问 URL。
     * 发生异常时仅在服务端记录日志并返回 null，避免向外暴露内部错误信息。
     *
     * @return 成功时返回 [AddAgentRegistrationResponse]；实例 URL 缺失或持久化失败时返回 null
     */
    fun createRegistration(): AddAgentRegistrationResponse? {
        val instanceUrl = instanceService.snapshot().url
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (instanceUrl == null) {
            log.warn("Cannot create agent registration token because instance URL is not configured")
            return null
        }

        val token = generateToken()
        val now = Instant.now()
        val expiredAt = now.plus(agentProperties.registrationTtl)
        val registration = AgentRegistration(
            token = token,
            used = false,
            createdAt = now,
            expiredAt = expiredAt
        )

        return try {
            agentRegistrationMapper.insert(registration)
            AddAgentRegistrationResponse(
                token = token,
                url = instanceUrl
            )
        } catch (ex: RuntimeException) {
            log.error("Failed to persist agent registration token", ex)
            null
        }
    }

    /**
     * 查询临时注册 token 的当前状态，供前端轮询使用。
     * 格式非法或不存在的 token 统一返回 [AgentErrorCode.INVALID_REGISTRATION_TOKEN]；
     * 数据库查询异常时仅记录服务端日志并返回 null。
     *
     * @param token 待查询的临时注册 token
     * @return 有效 token 返回对应状态，非法或不存在返回错误码；内部异常返回 null
     */
    fun getRegistrationStatus(token: String): Result<AgentRegistrationStatusResponse>? {
        if (!isValidTokenFormat(token)) {
            return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)
        }

        val record = try {
            agentRegistrationMapper.findStatusByToken(token)
        } catch (ex: RuntimeException) {
            log.error("Failed to query agent registration status", ex)
            return null
        } ?: return Result.error(AgentErrorCode.INVALID_REGISTRATION_TOKEN)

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
     * 使用密码学安全随机数生成 URL 安全的临时注册 token。
     *
     * @return 43 字符的 Base64URL 编码随机串
     */
    private fun generateToken(): String =
        EncodingSupport.encodeBase64Url(ByteArray(TOKEN_BYTES).also(secureRandom::nextBytes))
}
