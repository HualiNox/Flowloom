package com.mewrix.flowloom.core.agent.dto

import java.time.Instant

/**
 * 待确认的 Agent 注册挑战状态，由 `/register` 生成并按 Ed25519 公钥索引暂存，供后续 `/confirm` 验签使用。
 *
 * @property requestId 本次注册握手的服务端请求标识
 * @property challenge 服务端生成的明文随机挑战串
 * @property ed25519PublicKey Agent 的 32 字节原始 Ed25519 身份公钥
 * @property expiredAt 挑战过期时间
 */
data class PendingAgentRegistration(
    val requestId: String,
    val challenge: String,
    val ed25519PublicKey: ByteArray,
    val expiredAt: Instant
) {
    override fun equals(other: Any?): Boolean =
        this === other || (
                other is PendingAgentRegistration &&
                        requestId == other.requestId &&
                        challenge == other.challenge &&
                        ed25519PublicKey.contentEquals(other.ed25519PublicKey) &&
                        expiredAt == other.expiredAt
                )

    override fun hashCode(): Int {
        var result = requestId.hashCode()
        result = 31 * result + challenge.hashCode()
        result = 31 * result + ed25519PublicKey.contentHashCode()
        result = 31 * result + expiredAt.hashCode()
        return result
    }
}
