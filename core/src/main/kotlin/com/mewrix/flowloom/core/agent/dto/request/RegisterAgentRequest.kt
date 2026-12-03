package com.mewrix.flowloom.core.agent.dto.request

/**
 * Agent 注册请求体。Agent 身份公钥通过 `X-Agent-Id` 请求头传递。
 *
 * @property token 临时注册 token
 */
data class RegisterAgentRequest(
    val token: String
)
