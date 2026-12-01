package com.mewrix.flowloom.core.agent.dto.response

/**
 * 创建 Agent 注册凭证接口的响应数据。
 *
 * @property token 随机生成的临时注册 token
 * @property url 当前实例对外访问基础 URL
 */
data class AddAgentRegistrationResponse(
    val token: String,
    val url: String
)
