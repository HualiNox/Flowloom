package com.mewrix.flowloom.core.agent.dto

import com.mewrix.flowloom.core.agent.dto.response.RegisterAgentResponse

/**
 * `/register` 接口成功后的服务层输出，包含响应头元数据与响应体。
 *
 * @property serverPubKey 服务端临时 X25519 公钥（Base64URL）
 * @property nonce AES-256-GCM 12 字节随机 Nonce（Base64URL）
 * @property body 包含 `requestId` 与加密 `challenge` 的响应体
 */
data class RegisterAgentPayload(
    val serverPubKey: String,
    val nonce: String,
    val body: RegisterAgentResponse
)
