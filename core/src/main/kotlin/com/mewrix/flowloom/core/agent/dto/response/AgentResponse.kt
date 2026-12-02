package com.mewrix.flowloom.core.agent.dto.response

import java.time.Instant

/**
 * 已注册 Agent 设备概要与详情响应数据。
 *
 * @property id Agent 唯一标识（32 字节 Ed25519 公钥的 Base64URL 编码）
 * @property createdAt 首次完成注册时间
 */
data class AgentResponse(
    val id: String,
    val createdAt: Instant?
)
