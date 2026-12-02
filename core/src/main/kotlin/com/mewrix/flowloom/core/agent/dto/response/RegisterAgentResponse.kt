package com.mewrix.flowloom.core.agent.dto.response

/**
 * Agent 注册挑战响应数据。
 * 配合响应头 `X-Server-Pubkey` 与 `X-Nonce` 使用 X25519 + HKDF-SHA256 + AES-256-GCM 解密。
 *
 * @property requestId 本次注册请求的服务端随机标识，同时参与 HKDF `info` 派生
 * @property challenge 使用派生对称密钥与响应头 `X-Nonce` 进行 AES-256-GCM 加密后的 Base64URL 密文（含 16 字节认证标签）
 */
data class RegisterAgentResponse(
    val requestId: String,
    val challenge: String
)
