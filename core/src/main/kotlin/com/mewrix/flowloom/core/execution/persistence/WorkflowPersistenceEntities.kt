package com.mewrix.flowloom.core.execution.persistence

import java.time.Instant

/**
 * 工作流定义持久化实体，对应 `workflow_definition` 表。
 */
data class WorkflowDefinitionEntity(
    var id: String = "",
    var name: String = "",
    var script: String = "",
    var agentId: String? = null,
    var agentTagsJson: String = "[]",
    var triggerType: String = "MANUAL",
    var triggerConfigJson: String = "{}",
    var overlapPolicy: String = "SKIP",
    var maxConcurrentRuns: Int? = null,
    var enabled: Boolean = true,
    var limitsJson: String? = null,
    var defaultBindingsJson: String = "{}",
    var metadataJson: String = "{}",
    var nextRunNumber: Long = 0L,
    var totalRuns: Long = 0L,
    var succeededRuns: Long = 0L,
    var failedRuns: Long = 0L,
    var cancelledRuns: Long = 0L,
    var skippedRuns: Long = 0L,
    var hasLastSucceededOutput: Boolean = false,
    var lastSucceededOutputJson: String? = null,
    var lastChangedOutputJson: String? = null,
    var lastChangedAt: Instant? = null,
    var createdAt: Instant? = null,
    var updatedAt: Instant? = null
)

/**
 * 工作流单次执行记录持久化实体，对应 `workflow_run` 表。
 */
data class WorkflowRunEntity(
    var runId: String = "",
    var taskId: String = "",
    var runNumber: Long = 0L,
    var message: String? = null,
    var agentId: String? = null,
    var agentHostname: String? = null,
    var agentTagsJson: String = "[]",
    var triggerSource: String = "MANUAL",
    var status: String = "PENDING",
    var startedAt: Instant? = null,
    var finishedAt: Instant? = null,
    var durationMs: Long? = null,
    var instructionsExecuted: Long? = null,
    var outputJson: String? = null,
    var outputChanged: Boolean = false,
    var logsJson: String = "[]",
    var stepsJson: String = "[]",
    var errorCode: String? = null,
    var errorMessage: String? = null,
    var chainDepth: Int = 0,
    var triggerEventJson: String? = null
)

/**
 * 工作流步骤级流式终端日志分片持久化实体，对应 `workflow_run_log` 表。
 */
data class WorkflowRunLogEntity(
    var runId: String = "",
    var seq: Long = 0L,
    var stepIndex: Int? = null,
    var stream: String = "STDOUT",
    var text: String = "",
    var timestamp: Instant? = null
)
