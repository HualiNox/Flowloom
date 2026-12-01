package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * Agent 模块业务码。
 * 为避免暴露内部详情，不配置国际化错误消息键，仅向调用方返回业务码。
 */
enum class AgentErrorCode(
    private val messageKey: String? = null
) : ErrorCode {
    /** 临时注册 token 无效或不存在 */
    INVALID_REGISTRATION_TOKEN;

    override fun getCode(): String = this.name

    override fun getMessageKey(): String? = this.messageKey
}
