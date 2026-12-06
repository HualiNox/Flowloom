package com.mewrix.flowloom.core.execution.dto

import com.mewrix.flowloom.core.execution.ExecutionRun
import com.mewrix.flowloom.core.execution.OverlapPolicy
import com.mewrix.flowloom.core.execution.TaskSnapshot

/**
 * 工作流触发器类型 DTO 枚举。
 */
enum class WorkflowTriggerType {
    MANUAL,
    INTERVAL,
    CRON,
    EVENT
}

/**
 * 工作流触发器配置 DTO。
 */
data class WorkflowTriggerDto(
    val type: WorkflowTriggerType = WorkflowTriggerType.MANUAL,
    val everyMs: Long? = null,
    val initialDelayMs: Long? = null,
    val cronExpression: String? = null,
    val zoneId: String? = null,
    val eventType: String? = null
)

/**
 * 从脚本文本 `defineWorkflow(...)` 中静态提取的工作流定义元数据。
 */
data class WorkflowDslMetadataDto(
    val id: String? = null,
    val name: String? = null,
    val trigger: WorkflowTriggerDto? = null,
    val overlapPolicy: OverlapPolicy? = null,
    val maxConcurrentRuns: Int? = null,
    val enabled: Boolean? = null,
    val timeoutMs: Long? = null,
    val maxInstructions: Long? = null,
    val defaultBindings: Map<String, Any?> = emptyMap(),
    val steps: List<String> = emptyList()
)

/**
 * 单个下发给前端 Monaco Editor 的 TypeScript `.d.ts` 声明库描述。
 */
data class WorkflowDtsLibraryDto(
    val filePath: String,
    val content: String
)

/**
 * 工作流脚本运行时 TypeScript 类型声明下发响应体。
 */
data class WorkflowRuntimeDtsResponse(
    val version: String,
    val libs: List<WorkflowDtsLibraryDto>
)

/**
 * 工作流密钥元数据（不包含明文值）。
 */
data class WorkflowSecretItemDto(
    val name: String,
    val updatedAt: String? = null
)

/**
 * 工作流密钥列表响应体。
 */
data class WorkflowSecretListResponse(
    val items: List<WorkflowSecretItemDto>
)

/**
 * 新增或更新工作流密钥请求体。
 */
data class PutWorkflowSecretRequest(
    val value: String
)

/**
 * 创建或更新工作流任务请求体。
 */
data class SaveWorkflowRequest(
    val id: String? = null,
    val name: String,
    val script: String,
    val sourceCode: String? = null,
    val trigger: WorkflowTriggerDto = WorkflowTriggerDto(),
    val overlapPolicy: OverlapPolicy = OverlapPolicy.SKIP,
    val maxConcurrentRuns: Int? = null,
    val enabled: Boolean = true,
    val timeoutMs: Long? = null,
    val maxInstructions: Long? = null,
    val defaultBindings: Map<String, Any?> = emptyMap()
)

/**
 * 切换工作流启用状态请求体。
 */
data class ToggleWorkflowEnabledRequest(
    val enabled: Boolean
)

/**
 * 触发执行工作流请求体。
 */
data class RunWorkflowRequest(
    val bindings: Map<String, Any?> = emptyMap(),
    val async: Boolean = false
)

/**
 * 校验脚本语法请求体。
 */
data class ValidateWorkflowScriptRequest(
    val script: String,
    val sourceName: String? = null
)

/**
 * 校验脚本语法与 DSL 解析响应体。
 */
data class ValidateWorkflowScriptResponse(
    val valid: Boolean,
    val errorMessage: String? = null,
    val line: Int? = null,
    val column: Int? = null,
    val hasDsl: Boolean = false,
    val dsl: WorkflowDslMetadataDto? = null
)

/**
 * 发布工作流事件请求体。
 */
data class PublishWorkflowEventRequest(
    val eventType: String,
    val payload: Map<String, Any?> = emptyMap()
)

/**
 * 工作流定义响应 DTO。
 */
data class WorkflowDefinitionResponse(
    val id: String,
    val name: String,
    val script: String,
    val sourceCode: String,
    val trigger: WorkflowTriggerDto,
    val overlapPolicy: OverlapPolicy,
    val maxConcurrentRuns: Int?,
    val enabled: Boolean,
    val timeoutMs: Long?,
    val maxInstructions: Long?,
    val defaultBindings: Map<String, Any?>,
    val updatedAt: String?,
    val hasDsl: Boolean = false,
    val steps: List<String> = emptyList()
)

/**
 * 工作流摘要（定义 + 运行快照）。
 */
data class WorkflowSummaryResponse(
    val definition: WorkflowDefinitionResponse,
    val snapshot: TaskSnapshot
)

/**
 * 工作流列表响应体。
 */
data class WorkflowListResponse(
    val items: List<WorkflowSummaryResponse>
)

/**
 * 工作流历史执行记录列表响应体。
 */
data class WorkflowHistoryResponse(
    val items: List<ExecutionRun>
)

/**
 * 异步派发句柄响应体。
 */
data class WorkflowLaunchResponse(
    val runId: String,
    val taskId: String
)

/**
 * 事件发布响应体。
 */
data class WorkflowEventPublishResponse(
    val launches: List<WorkflowLaunchResponse>
)

/**
 * 取消执行响应体。
 */
data class CancelWorkflowRunResponse(
    val runId: String,
    val cancelled: Boolean
)
