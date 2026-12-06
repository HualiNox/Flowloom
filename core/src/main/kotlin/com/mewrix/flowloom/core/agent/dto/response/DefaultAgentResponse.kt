package com.mewrix.flowloom.core.agent.dto.response

/**
 * 当前默认执行 Agent 查询与设置响应数据。
 *
 * @property agentId 当前默认执行 Agent 唯一标识；未配置时为 null
 * @property agent 当前默认执行 Agent 详情；未配置时为 null
 */
data class DefaultAgentResponse(
    val agentId: String? = null,
    val agent: AgentResponse? = null
)
