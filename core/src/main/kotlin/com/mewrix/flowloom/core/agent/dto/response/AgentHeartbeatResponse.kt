package com.mewrix.flowloom.core.agent.dto.response

import java.time.Instant

/**
 * Agent 心跳响应数据。
 *
 * @property agentId Agent 唯一标识
 * @property lastHeartbeatAt 服务端记录的本次心跳时间
 */
data class AgentHeartbeatResponse(
    val agentId: String,
    val lastHeartbeatAt: Instant
)
