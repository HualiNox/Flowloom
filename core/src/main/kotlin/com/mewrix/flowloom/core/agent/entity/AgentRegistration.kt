package com.mewrix.flowloom.core.agent.entity

import java.time.Instant
import java.util.UUID

/**
 * Agent 注册临时 token 实体，对应 `agent_registration` 表。
 *
 * @property id 主键 UUID
 * @property tokenHash 一次性注册 token 的 SHA-256 哈希值
 * @property used 是否已使用
 * @property usedAt 使用时间
 * @property createdAt 创建时间
 * @property expiredAt 过期时间
 */
data class AgentRegistration(
    var id: UUID? = null,
    var tokenHash: String = "",
    var used: Boolean = false,
    var usedAt: Instant? = null,
    var createdAt: Instant? = null,
    var expiredAt: Instant? = null
)
