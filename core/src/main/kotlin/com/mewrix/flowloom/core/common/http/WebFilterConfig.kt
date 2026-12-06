package com.mewrix.flowloom.core.common.http

import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.agent.filter.AgentAuthFilter
import com.mewrix.flowloom.core.agent.filter.AgentResponseEncryptionFilter
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.agent.properties.AgentProperties
import com.mewrix.flowloom.core.bootstrap.BootstrapFilter
import com.mewrix.flowloom.core.bootstrap.BootstrapService
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.databind.ObjectMapper

/**
 * Servlet Filter 显式按路径挂载配置，替代隐式全路径（all paths）注册。
 *
 * - [BootstrapFilter]（`order = 10`）：挂载到 `/api/v1/...` 路径，覆盖 MVC 与 WebSocket 的系统引导阶段门禁；
 * - [AgentAuthFilter]（`order = 30`）：按端点语义分别挂载至未入库注册确认接口（`requireRegisteredAgent = false`）
 *   与已注册设备运行态 HTTP 保底接口（`requireRegisteredAgent = true`）；
 * - [AgentResponseEncryptionFilter]（`order = 40`）：仅挂载至上述需要密文响应的 Agent HTTP 接口。
 */
@Configuration
class WebFilterConfig {

    companion object {
        private const val ORDER_BOOTSTRAP = 10
        private const val ORDER_AGENT_AUTH = 30
        private const val ORDER_AGENT_RESPONSE_ENCRYPTION = 40

        private const val AGENT_CONFIRM_URL = "/api/v1/agent/register/confirm"
        private const val AGENT_HEARTBEAT_URL = "/api/v1/agent/heartbeat"
        private const val AGENT_METADATA_URL = "/api/v1/agent/metadata"
    }

    @Bean
    fun bootstrapFilterRegistration(
        bootstrapService: BootstrapService,
        apiResponseFactory: ApiResponseFactory,
        objectMapper: ObjectMapper
    ): FilterRegistrationBean<BootstrapFilter> =
        FilterRegistrationBean(BootstrapFilter(bootstrapService, apiResponseFactory, objectMapper)).apply {
            addUrlPatterns("/api/v1/*")
            order = ORDER_BOOTSTRAP
        }

    @Bean
    fun agentConfirmAuthFilterRegistration(
        agentProperties: AgentProperties,
        agentChallengeCrypto: AgentChallengeCrypto,
        agentMapper: AgentMapper,
        apiResponseFactory: ApiResponseFactory,
        objectMapper: ObjectMapper
    ): FilterRegistrationBean<AgentAuthFilter> =
        FilterRegistrationBean(
            AgentAuthFilter(
                agentProperties = agentProperties,
                agentChallengeCrypto = agentChallengeCrypto,
                agentMapper = agentMapper,
                apiResponseFactory = apiResponseFactory,
                objectMapper = objectMapper,
                requireRegisteredAgent = false
            )
        ).apply {
            addUrlPatterns(AGENT_CONFIRM_URL)
            order = ORDER_AGENT_AUTH
        }

    @Bean
    fun agentRuntimeAuthFilterRegistration(
        agentProperties: AgentProperties,
        agentChallengeCrypto: AgentChallengeCrypto,
        agentMapper: AgentMapper,
        apiResponseFactory: ApiResponseFactory,
        objectMapper: ObjectMapper
    ): FilterRegistrationBean<AgentAuthFilter> =
        FilterRegistrationBean(
            AgentAuthFilter(
                agentProperties = agentProperties,
                agentChallengeCrypto = agentChallengeCrypto,
                agentMapper = agentMapper,
                apiResponseFactory = apiResponseFactory,
                objectMapper = objectMapper,
                requireRegisteredAgent = true
            )
        ).apply {
            addUrlPatterns(AGENT_HEARTBEAT_URL, AGENT_METADATA_URL)
            order = ORDER_AGENT_AUTH
        }

    @Bean
    fun agentResponseEncryptionFilterRegistration(
        agentChallengeCrypto: AgentChallengeCrypto,
        apiResponseFactory: ApiResponseFactory,
        objectMapper: ObjectMapper
    ): FilterRegistrationBean<AgentResponseEncryptionFilter> =
        FilterRegistrationBean(
            AgentResponseEncryptionFilter(
                agentChallengeCrypto = agentChallengeCrypto,
                apiResponseFactory = apiResponseFactory,
                objectMapper = objectMapper
            )
        ).apply {
            addUrlPatterns(AGENT_CONFIRM_URL, AGENT_HEARTBEAT_URL, AGENT_METADATA_URL)
            order = ORDER_AGENT_RESPONSE_ENCRYPTION
        }
}
