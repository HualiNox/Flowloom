package com.mewrix.flowloom.core.execution.variable

import com.mewrix.flowloom.core.database.DatabaseManager
import com.mewrix.flowloom.core.execution.ExecutionErrorCode
import com.mewrix.flowloom.core.execution.ExecutionException
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

/**
 * 普通环境变量管理与解析服务（全局 GLOBAL + 工作流级 WORKFLOW）。
 *
 * - 变量名必须符合环境变量标识符规范（`^[A-Za-z_][A-Za-z0-9_]*$`，长度不超过 128），
 *   同时保留脚本运行时辅助方法名 `get` / `has` / `all` 避免与 `env.*` 冲突；
 * - 作用域优先级：`GLOBAL < WORKFLOW < 单次触发 envOverrides < shell 命令局部 env`；
 * - 未完成引导配置数据库时读写静默退化，保证引导阶段安全启动。
 */
@Service
class WorkflowVariableService(
    private val databaseManager: DatabaseManager,
    private val variableMapper: WorkflowVariableMapper
) {

    fun listByScope(scopeType: VariableScopeType, rawScopeId: String?): List<WorkflowVariableDto> {
        if (!databaseManager.isConfigured()) {
            return emptyList()
        }
        val scopeId = normalizeScopeId(scopeType, rawScopeId)
        return variableMapper.findByScope(scopeType.name, scopeId).map(::toDto)
    }

    fun listEffectiveForWorkflow(workflowId: String): List<EffectiveWorkflowVariableDto> {
        if (!databaseManager.isConfigured()) {
            return emptyList()
        }
        val normalizedId = workflowId.trim()
        if (normalizedId.isEmpty()) {
            throw ExecutionException(ExecutionErrorCode.INVALID_VARIABLE, "Workflow id must not be blank")
        }
        val globals = variableMapper.findByScope(VariableScopeType.GLOBAL.name, "")
        val locals = variableMapper.findByScope(VariableScopeType.WORKFLOW.name, normalizedId)

        val merged = LinkedHashMap<String, EffectiveWorkflowVariableDto>()
        for (item in globals) {
            merged[item.name] = EffectiveWorkflowVariableDto(
                name = item.name,
                value = item.value,
                sourceScope = VariableScopeType.GLOBAL,
                overridden = false,
                description = item.description
            )
        }
        for (item in locals) {
            val hadGlobal = merged.containsKey(item.name)
            merged[item.name] = EffectiveWorkflowVariableDto(
                name = item.name,
                value = item.value,
                sourceScope = VariableScopeType.WORKFLOW,
                overridden = hadGlobal,
                description = item.description
            )
        }
        return merged.values.sortedBy { it.name }
    }

    fun upsert(request: UpsertWorkflowVariableRequest): WorkflowVariableDto {
        ensureDbConfigured()
        val scopeId = normalizeScopeId(request.scopeType, request.scopeId)
        val name = normalizeAndValidateName(request.name)
        val value = validateValue(request.value)
        val description = normalizeDescription(request.description)
        val now = Instant.now()

        val candidate = WorkflowVariableEntity(
            id = UUID.randomUUID().toString(),
            scopeType = request.scopeType.name,
            scopeId = scopeId,
            name = name,
            value = value,
            description = description,
            createdAt = now,
            updatedAt = now
        )
        variableMapper.upsertByScopeAndName(candidate)
        val persisted = variableMapper.findByScopeAndName(request.scopeType.name, scopeId, name)
            ?: candidate
        return toDto(persisted)
    }

    fun updateById(id: String, request: UpdateWorkflowVariableRequest): WorkflowVariableDto {
        ensureDbConfigured()
        val normalizedId = id.trim()
        val existing = variableMapper.findById(normalizedId)
            ?: throw ExecutionException(ExecutionErrorCode.VARIABLE_NOT_FOUND, "Variable not found: $id")

        val nextName = if (request.name != null) {
            normalizeAndValidateName(request.name)
        } else {
            existing.name
        }
        val nextValue = validateValue(request.value)
        val nextDescription = normalizeDescription(request.description)

        if (nextName != existing.name) {
            val conflict = variableMapper.findByScopeAndName(existing.scopeType, existing.scopeId, nextName)
            if (conflict != null && conflict.id != existing.id) {
                throw ExecutionException(
                    ExecutionErrorCode.INVALID_VARIABLE,
                    "Variable already exists in this scope: $nextName"
                )
            }
        }

        val updated = existing.copy(
            name = nextName,
            value = nextValue,
            description = nextDescription,
            updatedAt = Instant.now()
        )
        variableMapper.updateById(updated)
        return toDto(updated)
    }

    fun deleteById(id: String): Boolean {
        if (!databaseManager.isConfigured()) {
            return false
        }
        return variableMapper.deleteById(id.trim()) > 0
    }

    fun deleteByWorkflowId(workflowId: String) {
        if (!databaseManager.isConfigured()) {
            return
        }
        val normalized = workflowId.trim()
        if (normalized.isNotEmpty()) {
            variableMapper.deleteByWorkflowId(normalized)
        }
    }

    /**
     * 解析单次工作流执行的最终生效普通环境变量（全局 + 工作流级 + 单次触发覆盖）。
     */
    fun resolveEffectiveEnv(
        workflowId: String,
        runOverrides: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val resolved = LinkedHashMap<String, String>()
        if (databaseManager.isConfigured()) {
            for (item in variableMapper.findByScope(VariableScopeType.GLOBAL.name, "")) {
                resolved[item.name] = item.value
            }
            val normalizedId = workflowId.trim()
            if (normalizedId.isNotEmpty()) {
                for (item in variableMapper.findByScope(VariableScopeType.WORKFLOW.name, normalizedId)) {
                    resolved[item.name] = item.value
                }
            }
        }
        for ((rawKey, rawVal) in runOverrides) {
            val validKey = normalizeAndValidateName(rawKey)
            resolved[validKey] = validateValue(rawVal)
        }
        return resolved
    }

    fun normalizeAndValidateEnvOverrides(raw: Map<String, String>?): Map<String, String> {
        if (raw.isNullOrEmpty()) {
            return emptyMap()
        }
        if (raw.size > MAX_RUN_ENV_OVERRIDES) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_VARIABLE,
                "Environment variable overrides cannot exceed $MAX_RUN_ENV_OVERRIDES entries"
            )
        }
        val result = LinkedHashMap<String, String>(raw.size)
        for ((key, value) in raw) {
            val validKey = normalizeAndValidateName(key)
            result[validKey] = validateValue(value)
        }
        return result
    }

    private fun ensureDbConfigured() {
        if (!databaseManager.isConfigured()) {
            throw IllegalStateException("Database is not configured yet")
        }
    }

    private fun normalizeScopeId(scopeType: VariableScopeType, rawScopeId: String?): String {
        return when (scopeType) {
            VariableScopeType.GLOBAL -> ""
            VariableScopeType.WORKFLOW -> rawScopeId?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw ExecutionException(
                    ExecutionErrorCode.INVALID_VARIABLE,
                    "scopeId is required for WORKFLOW variable scope"
                )
        }
    }

    private fun normalizeAndValidateName(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_NAME_LENGTH) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_VARIABLE,
                "Variable name must be 1..$MAX_NAME_LENGTH characters"
            )
        }
        if (!NAME_PATTERN.matches(trimmed)) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_VARIABLE,
                "Variable name '$trimmed' must start with a letter or '_' and contain only letters, digits, or '_'"
            )
        }
        if (RESERVED_NAMES.contains(trimmed)) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_VARIABLE,
                "Variable name '$trimmed' is reserved by runtime env helper"
            )
        }
        return trimmed
    }

    private fun validateValue(rawValue: String): String {
        if (rawValue.length > MAX_VALUE_LENGTH) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_VARIABLE,
                "Variable value exceeds maximum length ($MAX_VALUE_LENGTH characters)"
            )
        }
        return rawValue
    }

    private fun normalizeDescription(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.take(MAX_DESCRIPTION_LENGTH)
    }

    private fun toDto(entity: WorkflowVariableEntity): WorkflowVariableDto {
        val scope = enumValues<VariableScopeType>().firstOrNull { it.name == entity.scopeType }
            ?: VariableScopeType.GLOBAL
        return WorkflowVariableDto(
            id = entity.id,
            scopeType = scope,
            scopeId = entity.scopeId,
            name = entity.name,
            value = entity.value,
            description = entity.description,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt
        )
    }

    companion object {
        private const val MAX_NAME_LENGTH = 128
        private const val MAX_VALUE_LENGTH = 65_536
        private const val MAX_DESCRIPTION_LENGTH = 255
        private const val MAX_RUN_ENV_OVERRIDES = 128
        private val NAME_PATTERN = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
        private val RESERVED_NAMES = setOf("get", "has", "all")
    }
}
