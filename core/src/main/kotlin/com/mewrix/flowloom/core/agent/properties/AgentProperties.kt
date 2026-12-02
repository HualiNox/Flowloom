package com.mewrix.flowloom.core.agent.properties

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Agent 注册与管理相关配置项。
 *
 * @property registrationTtl 临时注册 token 的有效期，默认为 15 分钟
 * @property registerTimestampSkew `/register` 请求头 `X-Timestamp` 允许的最大时钟偏移窗口，默认为 5 分钟
 */
@ConfigurationProperties(prefix = "flowloom.agent")
data class AgentProperties(
    val registrationTtl: Duration = Duration.ofMinutes(15),
    val registerTimestampSkew: Duration = Duration.ofMinutes(5)
) {
    init {
        require(!registrationTtl.isNegative && !registrationTtl.isZero) {
            "flowloom.agent.registration-ttl must be positive"
        }
        require(!registerTimestampSkew.isNegative && !registerTimestampSkew.isZero) {
            "flowloom.agent.register-timestamp-skew must be positive"
        }
    }
}
