package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * Core 执行引擎业务错误码。
 */
enum class ExecutionErrorCode(
    private val messageKey: String
) : ErrorCode {
    TASK_ALREADY_EXISTS("execution.task-already-exists"),
    TASK_NOT_FOUND("execution.task-not-found"),
    TASK_DISABLED("execution.task-disabled"),
    TASK_ALREADY_RUNNING("execution.task-already-running"),
    EXECUTION_CONCURRENCY_LIMIT("execution.concurrency-limit"),
    EVENT_CHAIN_DEPTH_EXCEEDED("execution.event-chain-depth-exceeded"),
    RUN_NOT_FOUND("execution.run-not-found"),
    INVALID_TRIGGER("execution.invalid-trigger"),
    INVALID_SCRIPT("execution.invalid-script"),
    INVALID_SECRET("execution.invalid-secret"),
    SECRET_NOT_FOUND("execution.secret-not-found");

    override fun getCode(): String = name

    override fun getMessageKey(): String = messageKey
}
