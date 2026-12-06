package com.mewrix.flowloom.core.agent.dto.response

/**
 * 已注册 Agent 设备列表响应数据。
 *
 * @property agents 已注册设备列表（默认执行设备优先，其次按注册时间倒序排列）
 * @property defaultAgentId 当前默认执行 Agent 唯一标识；尚未配置时为 null
 */
data class AgentListResponse(
    val agents: List<AgentResponse>,
    val defaultAgentId: String? = null
)
