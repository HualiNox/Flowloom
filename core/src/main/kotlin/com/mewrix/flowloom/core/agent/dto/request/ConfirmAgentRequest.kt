package com.mewrix.flowloom.core.agent.dto.request

/**
 * Agent 注册确认请求体（由客户端使用 Ed25519 私钥对原始请求体字节流签名，放入 `X-Signature` 请求头）。
 *
 * @property challenge Agent 解密 `/register` 密文后得到的明文挑战串
 */
data class ConfirmAgentRequest(
    val challenge: String
)
