package com.mewrix.flowloom.core.agent.entity

import java.time.Instant

/**
 * 已注册 Agent 实体，对应 `agent` 表。
 *
 * @property id Agent 唯一标识（32 字节 Ed25519 公钥的 Base64URL 编码）
 * @property createdAt 首次完成注册时间
 */
data class Agent(
    var id: String = "",
    var createdAt: Instant? = null
)
