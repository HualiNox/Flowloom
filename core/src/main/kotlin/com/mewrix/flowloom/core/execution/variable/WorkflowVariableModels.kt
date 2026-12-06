package com.mewrix.flowloom.core.execution.variable

import java.time.Instant

/**
 * 普通环境变量作用域类型。
 */
enum class VariableScopeType {
    /** 全局共享环境变量（对所有工作流生效，可被工作流级同名变量覆盖） */
    GLOBAL,

    /** 绑定到指定工作流的环境变量 */
    WORKFLOW
}

/**
 * `workflow_variable` 持久化实体。
 */
data class WorkflowVariableEntity(
    var id: String = "",
    var scopeType: String = VariableScopeType.GLOBAL.name,
    var scopeId: String = "",
    var name: String = "",
    var value: String = "",
    var description: String? = null,
    var createdAt: Instant? = null,
    var updatedAt: Instant? = null
)

/**
 * 环境变量返回 DTO。
 */
data class WorkflowVariableDto(
    val id: String,
    val scopeType: VariableScopeType,
    val scopeId: String,
    val name: String,
    val value: String,
    val description: String? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null
)

/**
 * 工作流视角下的生效环境变量条目（标注来源为全局继承或当前工作流覆盖）。
 */
data class EffectiveWorkflowVariableDto(
    val name: String,
    val value: String,
    val sourceScope: VariableScopeType,
    val overridden: Boolean = false,
    val description: String? = null
)

data class WorkflowVariableListResponse(
    val items: List<WorkflowVariableDto>
)

data class EffectiveWorkflowVariablesResponse(
    val workflowId: String,
    val items: List<EffectiveWorkflowVariableDto>
)

data class UpsertWorkflowVariableRequest(
    val scopeType: VariableScopeType = VariableScopeType.GLOBAL,
    val scopeId: String? = null,
    val name: String,
    val value: String = "",
    val description: String? = null
)

data class UpdateWorkflowVariableRequest(
    val name: String? = null,
    val value: String,
    val description: String? = null
)
