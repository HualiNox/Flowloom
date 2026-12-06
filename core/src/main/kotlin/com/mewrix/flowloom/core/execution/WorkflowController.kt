package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.execution.dto.CancelWorkflowRunResponse
import com.mewrix.flowloom.core.execution.dto.PublishWorkflowEventRequest
import com.mewrix.flowloom.core.execution.dto.RunWorkflowRequest
import com.mewrix.flowloom.core.execution.dto.SaveWorkflowRequest
import com.mewrix.flowloom.core.execution.dto.ToggleWorkflowEnabledRequest
import com.mewrix.flowloom.core.execution.dto.ValidateWorkflowScriptRequest
import com.mewrix.flowloom.core.execution.dto.ValidateWorkflowScriptResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowDefinitionResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowEventPublishResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowHistoryResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowLaunchResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowListResponse
import com.mewrix.flowloom.core.execution.dto.PutWorkflowSecretRequest
import com.mewrix.flowloom.core.execution.dto.WorkflowRuntimeDtsResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowSecretItemDto
import com.mewrix.flowloom.core.execution.dto.WorkflowSecretListResponse
import com.mewrix.flowloom.core.execution.host.WorkflowSecretService
import com.mewrix.flowloom.core.execution.dto.WorkflowSummaryResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerType
import com.mewrix.flowloom.core.script.ScriptLimits
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 控制台管理员侧工作流与任务执行引擎接口控制器（受管理员会话拦截器与引导门禁保护）。
 */
@RestController
@RequestMapping("/api/v1/workflows")
class WorkflowController(
    private val executionEngine: ExecutionEngine,
    private val workflowDslRuntime: WorkflowDslRuntime,
    private val workflowDtsProvider: WorkflowDtsProvider,
    private val workflowSecretService: WorkflowSecretService,
    private val apiResponseFactory: ApiResponseFactory
) {

    /** 获取由 Core 下发的工作流脚本运行时 TypeScript 类型声明集合 */
    @GetMapping("/runtime/dts")
    fun getRuntimeDts(): ResponseEntity<ApiResponse<WorkflowRuntimeDtsResponse>> =
        okNoStore(workflowDtsProvider.buildRuntimeDts())

    /** 列出已配置的工作流密钥元数据（仅名称与更新时间，绝不返回明文值） */
    @GetMapping("/secrets")
    fun listSecrets(): ResponseEntity<ApiResponse<WorkflowSecretListResponse>> =
        okNoStore(WorkflowSecretListResponse(workflowSecretService.listSecrets()))

    /** 新增或覆盖指定名称的工作流密钥 */
    @PutMapping("/secrets/{name}")
    fun putSecret(
        @PathVariable name: String,
        @RequestBody request: PutWorkflowSecretRequest
    ): ResponseEntity<ApiResponse<WorkflowSecretItemDto>> =
        okNoStore(workflowSecretService.putSecret(name, request.value))

    /** 删除指定名称的工作流密钥 */
    @DeleteMapping("/secrets/{name}")
    fun deleteSecret(
        @PathVariable name: String
    ): ResponseEntity<ApiResponse<Unit>> {
        workflowSecretService.deleteSecret(name)
        return okNoStore(Unit)
    }

    @GetMapping
    fun listWorkflows(): ResponseEntity<ApiResponse<WorkflowListResponse>> {
        val items = executionEngine.listTasks().map { def ->
            toSummaryResponse(def)
        }
        return okNoStore(WorkflowListResponse(items))
    }

    @GetMapping("/{workflowId}")
    fun getWorkflow(
        @PathVariable workflowId: String
    ): ResponseEntity<ApiResponse<WorkflowSummaryResponse>> {
        val definition = executionEngine.getTask(workflowId)
            ?: throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $workflowId")
        return okNoStore(toSummaryResponse(definition))
    }

    @PostMapping
    fun createWorkflow(
        @RequestBody request: SaveWorkflowRequest
    ): ResponseEntity<ApiResponse<WorkflowSummaryResponse>> {
        val initialId = request.id?.trim()?.takeIf { it.isNotEmpty() }
            ?: "wf-${UUID.randomUUID().toString().substring(0, 8)}"
        val inspection = inspectOrThrow(request.script, "$initialId.js")
        val resolvedId = inspection.dsl?.id?.trim()?.takeIf { it.isNotEmpty() } ?: initialId
        val definition = toTaskDefinition(resolvedId, request, inspection)
        val registered = executionEngine.register(definition)
        return okNoStore(toSummaryResponse(registered))
    }

    @PutMapping("/{workflowId}")
    fun upsertWorkflow(
        @PathVariable workflowId: String,
        @RequestBody request: SaveWorkflowRequest
    ): ResponseEntity<ApiResponse<WorkflowSummaryResponse>> {
        val resolvedId = workflowId.trim()
        val inspection = inspectOrThrow(request.script, "$resolvedId.js")
        val definition = toTaskDefinition(resolvedId, request, inspection)
        val updated = executionEngine.upsert(definition)
        return okNoStore(toSummaryResponse(updated))
    }

    @DeleteMapping("/{workflowId}")
    fun deleteWorkflow(
        @PathVariable workflowId: String
    ): ResponseEntity<ApiResponse<Unit>> {
        val removed = executionEngine.unregister(workflowId, cancelActive = true)
        if (!removed) {
            throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $workflowId")
        }
        return okNoStore(Unit)
    }

    @PatchMapping("/{workflowId}/enabled")
    fun setWorkflowEnabled(
        @PathVariable workflowId: String,
        @RequestBody request: ToggleWorkflowEnabledRequest
    ): ResponseEntity<ApiResponse<WorkflowSummaryResponse>> {
        val updated = executionEngine.setEnabled(workflowId, request.enabled)
        return okNoStore(toSummaryResponse(updated))
    }

    @PostMapping("/{workflowId}/run")
    fun runWorkflow(
        @PathVariable workflowId: String,
        @RequestBody(required = false) request: RunWorkflowRequest?
    ): ResponseEntity<ApiResponse<ExecutionRun>> {
        val bindings = request?.bindings ?: emptyMap()
        val launch = executionEngine.submitManual(workflowId, bindings)
        if (request?.async == true) {
            val activeSnapshot = executionEngine.getRun(launch.runId) ?: ExecutionRun(
                runId = launch.runId,
                taskId = launch.taskId,
                triggerSource = TriggerSource.MANUAL,
                status = ExecutionStatus.PENDING,
                startedAt = Instant.now()
            )
            return okNoStore(activeSnapshot)
        }
        val run = launch.completion.get(60, TimeUnit.SECONDS)
        return okNoStore(run)
    }

    @GetMapping("/{workflowId}/runs")
    fun listWorkflowRuns(
        @PathVariable workflowId: String,
        @RequestParam(defaultValue = "30") limit: Int
    ): ResponseEntity<ApiResponse<WorkflowHistoryResponse>> {
        executionEngine.getTask(workflowId)
            ?: throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $workflowId")
        val runs = executionEngine.getHistory(workflowId, limit.coerceIn(1, 200))
        return okNoStore(WorkflowHistoryResponse(runs))
    }

    @GetMapping("/runs/{runId}")
    fun getWorkflowRun(
        @PathVariable runId: String
    ): ResponseEntity<ApiResponse<ExecutionRun>> {
        val run = executionEngine.getRun(runId)
            ?: throw ExecutionException(ExecutionErrorCode.RUN_NOT_FOUND, "Execution run not found: $runId")
        return okNoStore(run)
    }

    @PostMapping("/runs/{runId}/cancel")
    fun cancelWorkflowRun(
        @PathVariable runId: String
    ): ResponseEntity<ApiResponse<CancelWorkflowRunResponse>> {
        val cancelled = executionEngine.cancelRun(runId)
        return okNoStore(CancelWorkflowRunResponse(runId = runId, cancelled = cancelled))
    }

    @PostMapping("/validate")
    fun validateScript(
        @RequestBody request: ValidateWorkflowScriptRequest
    ): ResponseEntity<ApiResponse<ValidateWorkflowScriptResponse>> {
        val sourceName = request.sourceName?.trim()?.takeIf { it.isNotEmpty() } ?: "workflow.js"
        val inspection = workflowDslRuntime.inspect(request.script, sourceName)
        return okNoStore(
            ValidateWorkflowScriptResponse(
                valid = inspection.valid,
                errorMessage = inspection.errorMessage,
                line = inspection.line,
                column = inspection.column,
                hasDsl = inspection.hasDsl,
                dsl = inspection.dsl
            )
        )
    }

    @PostMapping("/events")
    fun publishEvent(
        @RequestBody request: PublishWorkflowEventRequest
    ): ResponseEntity<ApiResponse<WorkflowEventPublishResponse>> {
        val launches = executionEngine.publishEvent(request.eventType, request.payload)
            .map { WorkflowLaunchResponse(runId = it.runId, taskId = it.taskId) }
        return okNoStore(WorkflowEventPublishResponse(launches))
    }

    @ExceptionHandler(ExecutionException::class)
    fun handleExecutionException(ex: ExecutionException): ResponseEntity<ApiResponse<Unit>> {
        val status = when (ex.errorCode) {
            ExecutionErrorCode.TASK_NOT_FOUND,
            ExecutionErrorCode.RUN_NOT_FOUND,
            ExecutionErrorCode.SECRET_NOT_FOUND -> HttpStatus.NOT_FOUND

            ExecutionErrorCode.TASK_ALREADY_EXISTS,
            ExecutionErrorCode.TASK_ALREADY_RUNNING -> HttpStatus.CONFLICT

            ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT -> HttpStatus.TOO_MANY_REQUESTS

            ExecutionErrorCode.TASK_DISABLED,
            ExecutionErrorCode.EVENT_CHAIN_DEPTH_EXCEEDED,
            ExecutionErrorCode.INVALID_TRIGGER,
            ExecutionErrorCode.INVALID_SCRIPT,
            ExecutionErrorCode.INVALID_SECRET -> HttpStatus.BAD_REQUEST
        }
        return ResponseEntity.status(status)
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.error(ex.errorCode, ex.message))
    }

    private fun <T> okNoStore(data: T): ResponseEntity<ApiResponse<T>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(data))

    private fun inspectOrThrow(script: String, sourceName: String): WorkflowDslInspectionResult {
        val inspection = workflowDslRuntime.inspect(script, sourceName)
        if (!inspection.valid) {
            val location = if (inspection.line != null && inspection.column != null) {
                " (line ${inspection.line}, col ${inspection.column})"
            } else {
                ""
            }
            throw ExecutionException(
                ExecutionErrorCode.INVALID_SCRIPT,
                "Invalid workflow script$location: ${inspection.errorMessage ?: "Validation failed"}"
            )
        }
        return inspection
    }

    private fun toTaskDefinition(
        id: String,
        request: SaveWorkflowRequest,
        inspection: WorkflowDslInspectionResult
    ): TaskDefinition {
        val dsl = inspection.dsl
        val effectiveName = dsl?.name?.trim()?.takeIf { it.isNotEmpty() } ?: request.name.trim()
        if (effectiveName.isBlank()) {
            throw ExecutionException(ExecutionErrorCode.INVALID_TRIGGER, "Workflow name must not be blank")
        }

        val effectiveTriggerDto = dsl?.trigger ?: request.trigger
        val trigger = when (effectiveTriggerDto.type) {
            WorkflowTriggerType.MANUAL -> TaskTrigger.Manual
            WorkflowTriggerType.INTERVAL -> {
                val everyMs = effectiveTriggerDto.everyMs ?: throw ExecutionException(
                    ExecutionErrorCode.INVALID_TRIGGER,
                    "everyMs is required for INTERVAL trigger"
                )
                val initialDelayMs = effectiveTriggerDto.initialDelayMs ?: 0L
                TaskTrigger.Interval(
                    every = Duration.ofMillis(everyMs),
                    initialDelay = Duration.ofMillis(initialDelayMs)
                )
            }

            WorkflowTriggerType.CRON -> {
                val expr = effectiveTriggerDto.cronExpression?.trim().orEmpty()
                if (expr.isEmpty()) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "cronExpression is required for CRON trigger"
                    )
                }
                val zoneId = effectiveTriggerDto.zoneId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: ZoneId.systemDefault().id
                TaskTrigger.Cron(expression = expr, zoneId = zoneId)
            }

            WorkflowTriggerType.EVENT -> {
                val eventType = effectiveTriggerDto.eventType?.trim().orEmpty()
                TaskTrigger.Event(eventType = eventType)
            }
        }

        val effectiveOverlap = dsl?.overlapPolicy ?: request.overlapPolicy
        val effectiveMaxConcurrent = dsl?.maxConcurrentRuns ?: request.maxConcurrentRuns
        val effectiveEnabled = dsl?.enabled ?: request.enabled
        val effectiveTimeoutMs = dsl?.timeoutMs ?: request.timeoutMs
        val effectiveMaxInstructions = dsl?.maxInstructions ?: request.maxInstructions
        val effectiveBindings = dsl?.defaultBindings?.takeIf { it.isNotEmpty() }
            ?: request.defaultBindings

        val limits = if (effectiveTimeoutMs != null || effectiveMaxInstructions != null) {
            try {
                ScriptLimits(
                    maxInstructions = effectiveMaxInstructions,
                    timeout = effectiveTimeoutMs?.let { Duration.ofMillis(it) }
                )
            } catch (ex: IllegalArgumentException) {
                throw ExecutionException(
                    ExecutionErrorCode.INVALID_TRIGGER,
                    ex.message ?: "Invalid script limits",
                    ex
                )
            }
        } else {
            null
        }

        val metadata = LinkedHashMap<String, String>()
        metadata["sourceCode"] = request.sourceCode ?: request.script
        metadata["updatedAt"] = Instant.now().toString()
        metadata["hasDsl"] = inspection.hasDsl.toString()
        if (dsl != null && dsl.steps.isNotEmpty()) {
            metadata["dslSteps"] = dsl.steps.joinToString(STEP_DELIMITER)
        }

        return TaskDefinition(
            id = id,
            name = effectiveName,
            script = request.script,
            trigger = trigger,
            overlapPolicy = effectiveOverlap,
            maxConcurrentRuns = effectiveMaxConcurrent,
            enabled = effectiveEnabled,
            limits = limits,
            defaultBindings = effectiveBindings,
            metadata = metadata
        )
    }

    private fun toSummaryResponse(definition: TaskDefinition): WorkflowSummaryResponse {
        val snapshot = executionEngine.getSnapshot(definition.id) ?: TaskSnapshot(
            taskId = definition.id,
            enabled = definition.enabled,
            activeRuns = 0,
            totalRuns = 0L,
            succeededRuns = 0L,
            failedRuns = 0L,
            cancelledRuns = 0L,
            skippedRuns = 0L,
            lastRun = null,
            lastSucceededOutput = null,
            lastChangedOutput = null,
            lastChangedAt = null
        )
        return WorkflowSummaryResponse(
            definition = toDefinitionResponse(definition),
            snapshot = snapshot
        )
    }

    private fun toDefinitionResponse(definition: TaskDefinition): WorkflowDefinitionResponse {
        val triggerDto = when (val t = definition.trigger) {
            is TaskTrigger.Manual -> WorkflowTriggerDto(type = WorkflowTriggerType.MANUAL)
            is TaskTrigger.Interval -> WorkflowTriggerDto(
                type = WorkflowTriggerType.INTERVAL,
                everyMs = t.every.toMillis(),
                initialDelayMs = t.initialDelay.toMillis()
            )

            is TaskTrigger.Cron -> WorkflowTriggerDto(
                type = WorkflowTriggerType.CRON,
                cronExpression = t.expression,
                zoneId = t.zoneId
            )

            is TaskTrigger.Event -> WorkflowTriggerDto(
                type = WorkflowTriggerType.EVENT,
                eventType = t.eventType
            )
        }
        val hasDsl = definition.metadata["hasDsl"]?.toBoolean() ?: false
        val steps = definition.metadata["dslSteps"]
            ?.split(STEP_DELIMITER)
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        return WorkflowDefinitionResponse(
            id = definition.id,
            name = definition.name,
            script = definition.script,
            sourceCode = definition.metadata["sourceCode"] ?: definition.script,
            trigger = triggerDto,
            overlapPolicy = definition.overlapPolicy,
            maxConcurrentRuns = definition.maxConcurrentRuns,
            enabled = definition.enabled,
            timeoutMs = definition.limits?.timeout?.toMillis(),
            maxInstructions = definition.limits?.maxInstructions,
            defaultBindings = definition.defaultBindings,
            updatedAt = definition.metadata["updatedAt"],
            hasDsl = hasDsl,
            steps = steps
        )
    }

    companion object {
        private const val STEP_DELIMITER = "\u001F"
    }
}
