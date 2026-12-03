package com.mewrix.flowloom.core.agent.dto.request

/**
 * Agent 注册确认请求体（由客户端使用 Ed25519 私钥对原始请求体字节流签名，放入 `X-Signature` 请求头）。
 *
 * @property challenge Agent 解密 `/register` 密文后得到的明文挑战串
 * @property hostname 设备主机名
 * @property tag 设备标签
 * @property agentVersion Agent 软件版本号
 * @property os 操作系统标识（如 `linux`、`macos`、`windows`）
 * @property arch CPU 架构标识（如 `x86_64`、`aarch64`）
 */
data class ConfirmAgentRequest(
    val challenge: String,
    val hostname: String? = null,
    val tag: String? = null,
    val agentVersion: String? = null,
    val os: String? = null,
    val arch: String? = null
)
