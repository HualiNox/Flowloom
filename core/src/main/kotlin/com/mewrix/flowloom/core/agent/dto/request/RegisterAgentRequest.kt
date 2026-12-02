package com.mewrix.flowloom.core.agent.dto.request

/**
 * Agent 注册请求体。
 *
 * @property token 临时注册 token
 * @property ed25519PublicKey Agent 侧生成的 Ed25519 身份公钥（32 字节原始公钥的 Base64URL 编码）
 */
data class RegisterAgentRequest(
    val token: String,
    val ed25519PublicKey: String
)
