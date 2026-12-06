package com.mewrix.flowloom.core.execution.variable

import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.execution.ExecutionErrorCode
import com.mewrix.flowloom.core.execution.ExecutionException
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 控制台普通环境变量管理接口控制器（`/api/v1/variables`）。
 */
@RestController
@RequestMapping("/api/v1/variables")
class WorkflowVariableController(
    private val variableService: WorkflowVariableService,
    private val apiResponseFactory: ApiResponseFactory
) {

    @GetMapping
    fun listVariables(
        @RequestParam(defaultValue = "GLOBAL") scopeType: VariableScopeType,
        @RequestParam(required = false) scopeId: String?
    ): ResponseEntity<ApiResponse<WorkflowVariableListResponse>> {
        val items = variableService.listByScope(scopeType, scopeId)
        return okNoStore(WorkflowVariableListResponse(items))
    }

    @GetMapping("/effective")
    fun listEffectiveVariables(
        @RequestParam workflowId: String
    ): ResponseEntity<ApiResponse<EffectiveWorkflowVariablesResponse>> {
        val items = variableService.listEffectiveForWorkflow(workflowId)
        return okNoStore(EffectiveWorkflowVariablesResponse(workflowId = workflowId.trim(), items = items))
    }

    @PutMapping
    fun upsertVariable(
        @RequestBody request: UpsertWorkflowVariableRequest
    ): ResponseEntity<ApiResponse<WorkflowVariableDto>> {
        val saved = variableService.upsert(request)
        return okNoStore(saved)
    }

    @PutMapping("/{id}")
    fun updateVariable(
        @PathVariable id: String,
        @RequestBody request: UpdateWorkflowVariableRequest
    ): ResponseEntity<ApiResponse<WorkflowVariableDto>> {
        val updated = variableService.updateById(id, request)
        return okNoStore(updated)
    }

    @DeleteMapping("/{id}")
    fun deleteVariable(
        @PathVariable id: String
    ): ResponseEntity<ApiResponse<Unit>> {
        val deleted = variableService.deleteById(id)
        if (!deleted) {
            throw ExecutionException(ExecutionErrorCode.VARIABLE_NOT_FOUND, "Variable not found: $id")
        }
        return okNoStore(Unit)
    }

    @ExceptionHandler(ExecutionException::class)
    fun handleExecutionException(ex: ExecutionException): ResponseEntity<ApiResponse<Unit>> {
        val status = when (ex.errorCode) {
            ExecutionErrorCode.VARIABLE_NOT_FOUND,
            ExecutionErrorCode.TASK_NOT_FOUND -> HttpStatus.NOT_FOUND

            ExecutionErrorCode.INVALID_VARIABLE -> HttpStatus.BAD_REQUEST
            else -> HttpStatus.BAD_REQUEST
        }
        return ResponseEntity.status(status)
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.error(ex.errorCode, ex.message))
    }

    private fun <T> okNoStore(data: T): ResponseEntity<ApiResponse<T>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(data))
}
