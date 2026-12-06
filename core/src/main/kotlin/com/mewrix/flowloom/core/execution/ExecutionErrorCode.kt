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
    INVALID_VARIABLE("execution.invalid-variable"),
    VARIABLE_NOT_FOUND("execution.variable-not-found"),
    DEFAULT_AGENT_NOT_CONFIGURED("execution.default-agent-not-configured"),
    AGENT_NOT_FOUND("execution.agent-not-found"),
    AGENT_OFFLINE("execution.agent-offline"),
    NO_MATCHING_AGENT("execution.no-matching-agent"),
    AGENT_EXECUTION_DISPATCH_FAILED("execution.agent-dispatch-failed"),
    AGENT_DISCONNECTED("execution.agent-disconnected");

    override fun getCode(): String = name

    override fun getMessageKey(): String = messageKey
}
