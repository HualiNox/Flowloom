package com.mewrix.flowloom.core.script

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * 脚本沙箱引擎相关业务错误码。
 */
enum class ScriptErrorCode(
    private val messageKey: String
) : ErrorCode {
    SCRIPT_TOO_LARGE("script.too-large"),
    SCRIPT_SYNTAX_ERROR("script.syntax-error"),
    SCRIPT_INSTRUCTION_LIMIT("script.instruction-limit"),
    SCRIPT_EXECUTION_TIMEOUT("script.execution-timeout"),
    SCRIPT_STACK_OVERFLOW("script.stack-overflow"),
    SCRIPT_SECURITY_VIOLATION("script.security-violation"),
    SCRIPT_RUNTIME_ERROR("script.runtime-error");

    override fun getCode(): String = this.name

    override fun getMessageKey(): String = this.messageKey
}
