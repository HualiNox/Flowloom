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
import com.mewrix.flowloom.core.execution.dto.WorkflowSummaryResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerType
import com.mewrix.flowloom.core.script.ScriptLimits
import com.mewrix.flowloom.core.script.ScriptSandboxEngine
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
    private val scriptSandboxEngine: ScriptSandboxEngine,
    private val apiResponseFactory: ApiResponseFactory
) {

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
        val id = request.id?.trim()?.takeIf { it.isNotEmpty() }
            ?: "wf-${UUID.randomUUID().toString().substring(0, 8)}"
        val definition = toTaskDefinition(id, request)
        val registered = executionEngine.register(definition)
        return okNoStore(toSummaryResponse(registered))
    }

    @PutMapping("/{workflowId}")
    fun upsertWorkflow(
        @PathVariable workflowId: String,
        @RequestBody request: SaveWorkflowRequest
    ): ResponseEntity<ApiResponse<WorkflowSummaryResponse>> {
        val definition = toTaskDefinition(workflowId.trim(), request)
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
        val result = scriptSandboxEngine.validate(request.script, sourceName)
        return okNoStore(
            ValidateWorkflowScriptResponse(
                valid = result.valid,
                errorMessage = result.errorMessage,
                line = result.line,
                column = result.column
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
            ExecutionErrorCode.RUN_NOT_FOUND -> HttpStatus.NOT_FOUND

            ExecutionErrorCode.TASK_ALREADY_EXISTS,
            ExecutionErrorCode.TASK_ALREADY_RUNNING -> HttpStatus.CONFLICT

            ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT -> HttpStatus.TOO_MANY_REQUESTS

            ExecutionErrorCode.TASK_DISABLED,
            ExecutionErrorCode.EVENT_CHAIN_DEPTH_EXCEEDED,
            ExecutionErrorCode.INVALID_TRIGGER,
            ExecutionErrorCode.INVALID_SCRIPT -> HttpStatus.BAD_REQUEST
        }
        return ResponseEntity.status(status)
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.error(ex.errorCode, ex.message))
    }

    private fun <T> okNoStore(data: T): ResponseEntity<ApiResponse<T>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(data))

    private fun toTaskDefinition(id: String, request: SaveWorkflowRequest): TaskDefinition {
        if (request.name.isBlank()) {
            throw ExecutionException(ExecutionErrorCode.INVALID_TRIGGER, "Workflow name must not be blank")
        }
        val trigger = when (request.trigger.type) {
            WorkflowTriggerType.MANUAL -> TaskTrigger.Manual
            WorkflowTriggerType.INTERVAL -> {
                val everyMs = request.trigger.everyMs ?: throw ExecutionException(
                    ExecutionErrorCode.INVALID_TRIGGER,
                    "everyMs is required for INTERVAL trigger"
                )
                val initialDelayMs = request.trigger.initialDelayMs ?: 0L
                TaskTrigger.Interval(
                    every = Duration.ofMillis(everyMs),
                    initialDelay = Duration.ofMillis(initialDelayMs)
                )
            }

            WorkflowTriggerType.CRON -> {
                val expr = request.trigger.cronExpression?.trim().orEmpty()
                if (expr.isEmpty()) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "cronExpression is required for CRON trigger"
                    )
                }
                val zoneId = request.trigger.zoneId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: ZoneId.systemDefault().id
                TaskTrigger.Cron(expression = expr, zoneId = zoneId)
            }

            WorkflowTriggerType.EVENT -> {
                val eventType = request.trigger.eventType?.trim().orEmpty()
                TaskTrigger.Event(eventType = eventType)
            }
        }

        val limits = if (request.timeoutMs != null || request.maxInstructions != null) {
            try {
                ScriptLimits(
                    maxInstructions = request.maxInstructions,
                    timeout = request.timeoutMs?.let { Duration.ofMillis(it) }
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

        return TaskDefinition(
            id = id,
            name = request.name.trim(),
            script = request.script,
            trigger = trigger,
            overlapPolicy = request.overlapPolicy,
            maxConcurrentRuns = request.maxConcurrentRuns,
            enabled = request.enabled,
            limits = limits,
            defaultBindings = request.defaultBindings,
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
            updatedAt = definition.metadata["updatedAt"]
        )
    }
}
