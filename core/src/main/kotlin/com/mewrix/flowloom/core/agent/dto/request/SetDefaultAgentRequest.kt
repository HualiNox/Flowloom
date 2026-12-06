package com.mewrix.flowloom.core.agent.dto.request

/**
 * 设置或清除默认执行 Agent 的请求体。
 *
 * @property agentId 目标 Agent 唯一标识；传 null 或空字符串表示清除当前默认执行 Agent
 */
data class SetDefaultAgentRequest(
    val agentId: String? = null
)
