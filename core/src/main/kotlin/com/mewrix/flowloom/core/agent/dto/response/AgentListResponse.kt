package com.mewrix.flowloom.core.agent.dto.response

/**
 * 已注册 Agent 设备列表响应数据。
 *
 * @property agents 已注册设备列表（按注册时间倒序排列）
 */
data class AgentListResponse(
    val agents: List<AgentResponse>
)
