package com.mewrix.flowloom.core.bootstrap

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * 引导相关响应中的业务码及对应的国际化消息键。
 */
enum class BootstrapErrorCode(
    private val messageKey: String?
) : ErrorCode {
    /** 引导还没有完成，不允许访问普通接口 */
    INSTANCE_NOT_INITIALIZED("bootstrap.instance_not_initialized"),

    /** 引导已经完成，不允许再访问引导接口 */
    INSTANCE_ALREADY_INITIALIZED("bootstrap.instance_already_initialized"),

    /** 依赖的步骤还没有填写 */
    STEP_NOT_READY("bootstrap.step_not_ready"),

    /** 正在确认引导，暂时不能修改或重复确认 */
    BOOTSTRAP_CONFIRMING("bootstrap.confirming"),

    /** 还有步骤没有填写，不能确认 */
    BOOTSTRAP_INCOMPLETE("bootstrap.incomplete"),

    /** 写入文件失败，草稿保留，可以重试 */
    CONFIRM_FAILED("bootstrap.confirm_failed");

    override fun getCode(): String = this.name
    override fun getMessageKey(): String? = this.messageKey
}
