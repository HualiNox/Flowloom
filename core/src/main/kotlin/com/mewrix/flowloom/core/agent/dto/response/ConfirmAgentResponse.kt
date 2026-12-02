package com.mewrix.flowloom.core.agent.dto.response

/**
 * Agent 注册确认成功响应数据。
 *
 * @property agentId 已确认的 Agent 唯一标识（规范化 Base64URL 编码的 Ed25519 公钥）
 */
data class ConfirmAgentResponse(
    val agentId: String
)
