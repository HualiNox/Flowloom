package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * Agent 模块业务码。
 * 为避免暴露内部详情，不配置国际化错误消息键，仅向调用方返回业务码。
 */
enum class AgentErrorCode(
    private val messageKey: String? = null
) : ErrorCode {
    /** 临时注册 token 无效、已使用或已过期 */
    INVALID_REGISTRATION_TOKEN,

    /** 请求时间戳缺失、格式非法或超出允许的时间窗口 */
    INVALID_REQUEST_TIMESTAMP,

    /** 请求 Nonce 缺失、格式非法或已重复使用 */
    INVALID_REQUEST_NONCE,

    /** 提交的 X25519 或 Ed25519 公钥缺失、格式非法或未通过曲线校验 */
    INVALID_PUBLIC_KEY,

    /** 请求头签名缺失、格式非法或 Ed25519 验签失败 */
    INVALID_SIGNATURE,

    /** 注册挑战不存在、已过期或挑战内容不匹配 */
    INVALID_CHALLENGE,

    /** Agent ID 格式非法 */
    INVALID_AGENT_ID,

    /** 目标 Agent 不存在或已被删除 */
    AGENT_NOT_FOUND,

    /** 尚未配置默认执行 Agent，且调用方未显式指定目标 Agent */
    DEFAULT_AGENT_NOT_CONFIGURED,

    /** 心跳携带的设备指纹与服务端记录不一致，要求 Agent 更新设备信息 */
    FINGERPRINT_MISMATCH,

    /** 目标 Agent 当前未维持 WebSocket 主连接，无法建立实时终端 */
    AGENT_OFFLINE,

    /** 目标 Agent 并发远程终端会话数量已达上限 */
    TERMINAL_SESSION_LIMIT,

    /** 等待 Agent 打开远程登录终端超时 */
    TERMINAL_OPEN_TIMEOUT,

    /** Agent 无法启动系统登录终端会话 */
    TERMINAL_UNAVAILABLE;

    override fun getCode(): String = this.name

    override fun getMessageKey(): String? = this.messageKey
}
