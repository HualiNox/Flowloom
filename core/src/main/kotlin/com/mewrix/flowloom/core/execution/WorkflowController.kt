package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.execution.dto.CancelWorkflowRunResponse
import com.mewrix.flowloom.core.execution.dto.RunWorkflowRequest
import com.mewrix.flowloom.core.execution.dto.SaveWorkflowRequest
import com.mewrix.flowloom.core.execution.dto.ToggleWorkflowEnabledRequest
import com.mewrix.flowloom.core.execution.dto.ValidateWorkflowScriptRequest
import com.mewrix.flowloom.core.execution.dto.ValidateWorkflowScriptResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowDefinitionResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowHistoryResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowListResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowRunLogsResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowRuntimeDtsResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowStepSpecDto
import com.mewrix.flowloom.core.execution.dto.WorkflowSummaryResponse
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerType
import com.mewrix.flowloom.core.script.ScriptLimits
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import jakarta.annotation.PreDestroy
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 控制台管理员侧工作流与任务执行引擎接口控制器（受管理员会话拦截器与引导门禁保护）。
 */
@RestController
@RequestMapping("/api/v1/workflows")
class WorkflowController(
    private val executionEngine: ExecutionEngine,
    private val workflowDslRuntime: WorkflowDslRuntime,
    private val workflowDtsProvider: WorkflowDtsProvider,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) {

    private val sseKeepaliveExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "workflow-sse-keepalive").apply {
            isDaemon = true
        }
    }

    @PreDestroy
    fun shutdownKeepaliveExecutor() {
        sseKeepaliveExecutor.shutdownNow()
    }

    /** 获取由 Core 下发的工作流脚本运行时 TypeScript 类型声明集合 */
    @GetMapping("/runtime/dts")
    fun getRuntimeDts(): ResponseEntity<ApiResponse<WorkflowRuntimeDtsResponse>> =
        okNoStore(workflowDtsProvider.buildRuntimeDts())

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
        val envOverrides = request?.env ?: emptyMap()
        val definition = executionEngine.getTask(workflowId)
        val launch = executionEngine.submitManual(
            taskId = workflowId,
            extraBindings = bindings,
            envOverrides = envOverrides,
            agentIdOverride = request?.agentId,
            agentTagsOverride = request?.agentTags,
            message = request?.message
        )
        if (request?.async == true) {
            val overrideId = request.agentId?.trim()?.takeIf { it.isNotEmpty() }
            val overrideTags = normalizeAgentTags(request.agentTags)
            val fallbackTags = when {
                overrideId != null -> emptyList()
                overrideTags.isNotEmpty() -> overrideTags
                definition?.agentId != null -> emptyList()
                else -> definition?.agentTags.orEmpty()
            }
            val activeSnapshot = executionEngine.getRun(launch.runId) ?: ExecutionRun(
                runId = launch.runId,
                taskId = launch.taskId,
                runNumber = launch.runNumber,
                message = request.message?.trim()?.takeIf { it.isNotEmpty() },
                agentId = overrideId ?: definition?.agentId,
                agentTags = fallbackTags,
                triggerSource = TriggerSource.MANUAL,
                status = ExecutionStatus.PENDING,
                startedAt = Instant.now()
            )
            return okNoStore(activeSnapshot)
        }
        val waitMs = maxOf(60_000L, (definition?.limits?.timeout?.toMillis() ?: 30_000L) + 15_000L)
        val run = launch.completion.get(waitMs, TimeUnit.MILLISECONDS)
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

    @GetMapping("/runs/{runId}/logs")
    fun getWorkflowRunLogs(
        @PathVariable runId: String,
        @RequestParam(defaultValue = "0") afterSeq: Long,
        @RequestParam(required = false) stepIndex: Int?
    ): ResponseEntity<ApiResponse<WorkflowRunLogsResponse>> {
        val safeAfterSeq = afterSeq.coerceAtLeast(0L)
        val chunks = executionEngine.getRunLogs(runId, safeAfterSeq, stepIndex)
            ?: throw ExecutionException(ExecutionErrorCode.RUN_NOT_FOUND, "Execution run not found: $runId")
        val nextSeq = chunks.lastOrNull()?.seq ?: safeAfterSeq
        return okNoStore(
            WorkflowRunLogsResponse(
                runId = runId,
                chunks = chunks,
                nextSeq = nextSeq
            )
        )
    }

    /**
     * 实时推送工作流单次运行的步骤进展与步骤级流式终端日志（SSE）。
     * 事件类型：`snapshot`（初始全量运行状态 + 已有日志）、`step`（步骤/状态更新）、`log`（增量日志分片）、`done`（运行终态）。
     */
    @GetMapping("/runs/{runId}/stream", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun streamWorkflowRun(
        @PathVariable runId: String
    ): ResponseEntity<SseEmitter> {
        val emitter = SseEmitter(0L)
        val emitLock = ReentrantLock()
        val closed = AtomicBoolean(false)
        val doneSent = AtomicBoolean(false)
        val subscriptionRef = AtomicReference<AutoCloseable?>()
        val keepaliveRef = AtomicReference<ScheduledFuture<*>?>()

        fun cleanup() {
            if (closed.compareAndSet(false, true)) {
                keepaliveRef.getAndSet(null)?.cancel(false)
                subscriptionRef.getAndSet(null)?.close()
            }
        }

        fun sendKeepalive() {
            emitLock.withLock {
                if (closed.get()) {
                    return
                }
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"))
                } catch (_: Exception) {
                    cleanup()
                    runCatching { emitter.complete() }
                }
            }
        }

        fun sendEvent(name: String, payload: Any, completeAfter: Boolean = false) {
            emitLock.withLock {
                if (closed.get()) {
                    return
                }
                if (completeAfter && !doneSent.compareAndSet(false, true)) {
                    return
                }
                try {
                    val json = objectMapper.writeValueAsString(payload)
                    emitter.send(SseEmitter.event().name(name).data(json))
                    if (completeAfter) {
                        closed.set(true)
                        keepaliveRef.getAndSet(null)?.cancel(false)
                        subscriptionRef.getAndSet(null)?.close()
                        emitter.complete()
                    }
                } catch (_: Exception) {
                    cleanup()
                    runCatching { emitter.complete() }
                }
            }
        }

        emitter.onCompletion { cleanup() }
        emitter.onTimeout {
            cleanup()
            runCatching { emitter.complete() }
        }
        emitter.onError { cleanup() }

        val subscription = emitLock.withLock {
            executionEngine.subscribeRun(runId) { event ->
                when (event) {
                    is WorkflowRunStreamEvent.Snapshot ->
                        sendEvent("snapshot", mapOf("run" to event.run, "logs" to event.logs))

                    is WorkflowRunStreamEvent.StepUpdate ->
                        sendEvent("step", mapOf("run" to event.run))

                    is WorkflowRunStreamEvent.LogChunk ->
                        sendEvent("log", event.chunk)

                    is WorkflowRunStreamEvent.Done ->
                        sendEvent("done", mapOf("run" to event.run), completeAfter = true)
                }
            }
        } ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()

        if (closed.get()) {
            subscription.close()
        } else {
            subscriptionRef.set(subscription)
            val future = sseKeepaliveExecutor.scheduleAtFixedRate(
                { sendKeepalive() },
                SSE_KEEPALIVE_INTERVAL_SECONDS,
                SSE_KEEPALIVE_INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )
            keepaliveRef.set(future)
            if (closed.get()) {
                keepaliveRef.getAndSet(null)?.cancel(false)
            }
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noCache().noTransform())
            .header("X-Accel-Buffering", "no")
            .body(emitter)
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

    @ExceptionHandler(ExecutionException::class)
    fun handleExecutionException(ex: ExecutionException): ResponseEntity<ApiResponse<Unit>> {
        val status = when (ex.errorCode) {
            ExecutionErrorCode.TASK_NOT_FOUND,
            ExecutionErrorCode.RUN_NOT_FOUND,
            ExecutionErrorCode.AGENT_NOT_FOUND,
            ExecutionErrorCode.VARIABLE_NOT_FOUND -> HttpStatus.NOT_FOUND

            ExecutionErrorCode.TASK_ALREADY_EXISTS,
            ExecutionErrorCode.TASK_ALREADY_RUNNING -> HttpStatus.CONFLICT

            ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT -> HttpStatus.TOO_MANY_REQUESTS

            ExecutionErrorCode.AGENT_OFFLINE,
            ExecutionErrorCode.NO_MATCHING_AGENT,
            ExecutionErrorCode.AGENT_EXECUTION_DISPATCH_FAILED,
            ExecutionErrorCode.AGENT_DISCONNECTED -> HttpStatus.SERVICE_UNAVAILABLE

            ExecutionErrorCode.TASK_DISABLED,
            ExecutionErrorCode.EVENT_CHAIN_DEPTH_EXCEEDED,
            ExecutionErrorCode.INVALID_TRIGGER,
            ExecutionErrorCode.INVALID_SCRIPT,
            ExecutionErrorCode.INVALID_VARIABLE,
            ExecutionErrorCode.DEFAULT_AGENT_NOT_CONFIGURED -> HttpStatus.BAD_REQUEST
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

        val dslAgentId = dsl?.agentId?.trim()?.takeIf { it.isNotEmpty() }
        val dslAgentTags = normalizeAgentTags(dsl?.agentTags)
        val reqAgentId = request.agentId?.trim()?.takeIf { it.isNotEmpty() }
        val reqAgentTags = normalizeAgentTags(request.agentTags)

        val effectiveAgentId: String?
        val effectiveAgentTags: List<String>
        when {
            dslAgentId != null -> {
                effectiveAgentId = dslAgentId
                effectiveAgentTags = emptyList()
            }

            dslAgentTags.isNotEmpty() -> {
                effectiveAgentId = null
                effectiveAgentTags = dslAgentTags
            }

            reqAgentId != null -> {
                effectiveAgentId = reqAgentId
                effectiveAgentTags = emptyList()
            }

            else -> {
                effectiveAgentId = null
                effectiveAgentTags = reqAgentTags
            }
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
        if (dsl != null && dsl.stepGraph.isNotEmpty()) {
            metadata[METADATA_STEP_GRAPH] = objectMapper.writeValueAsString(dsl.stepGraph)
        }
        if (dsl != null && dsl.dagMode) {
            metadata[METADATA_DAG_MODE] = "true"
        }

        return TaskDefinition(
            id = id,
            name = effectiveName,
            script = request.script,
            agentId = effectiveAgentId,
            agentTags = effectiveAgentTags,
            trigger = trigger,
            overlapPolicy = effectiveOverlap,
            maxConcurrentRuns = effectiveMaxConcurrent,
            enabled = effectiveEnabled,
            limits = limits,
            defaultBindings = effectiveBindings,
            metadata = metadata
        )
    }

    private fun normalizeAgentTags(rawTags: List<String>?): List<String> {
        if (rawTags.isNullOrEmpty()) {
            return emptyList()
        }
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>(rawTags.size)
        for (raw in rawTags) {
            val tag = raw.trim()
            if (tag.isEmpty()) {
                continue
            }
            if (tag.length > MAX_AGENT_TAG_LENGTH) {
                throw ExecutionException(
                    ExecutionErrorCode.INVALID_TRIGGER,
                    "Agent tag exceeds maximum length ($MAX_AGENT_TAG_LENGTH): $tag"
                )
            }
            if (seen.add(tag.lowercase())) {
                result.add(tag)
            }
        }
        if (result.size > MAX_AGENT_TAGS) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_TRIGGER,
                "agentTags cannot exceed $MAX_AGENT_TAGS tags"
            )
        }
        return result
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
        val parsedGraph = definition.metadata[METADATA_STEP_GRAPH]
            ?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                runCatching {
                    objectMapper.readValue(raw, Array<WorkflowStepSpecDto>::class.java).toList()
                }.getOrNull()
            }
            ?.takeIf { it.isNotEmpty() }
            ?: steps.map { WorkflowStepSpecDto(name = it) }
        val dagMode = definition.metadata[METADATA_DAG_MODE]?.toBoolean()
            ?: parsedGraph.any { it.dependsOn.isNotEmpty() }

        return WorkflowDefinitionResponse(
            id = definition.id,
            name = definition.name,
            script = definition.script,
            sourceCode = definition.metadata["sourceCode"] ?: definition.script,
            agentId = definition.agentId,
            agentTags = definition.agentTags,
            trigger = triggerDto,
            overlapPolicy = definition.overlapPolicy,
            maxConcurrentRuns = definition.maxConcurrentRuns,
            enabled = definition.enabled,
            timeoutMs = definition.limits?.timeout?.toMillis(),
            maxInstructions = definition.limits?.maxInstructions,
            defaultBindings = definition.defaultBindings,
            updatedAt = definition.metadata["updatedAt"],
            hasDsl = hasDsl,
            steps = steps,
            stepGraph = parsedGraph,
            dagMode = dagMode
        )
    }

    companion object {
        private const val SSE_KEEPALIVE_INTERVAL_SECONDS = 25L
        private const val STEP_DELIMITER = "\u001F"
        private const val METADATA_STEP_GRAPH = "dslStepGraph"
        private const val METADATA_DAG_MODE = "dslDagMode"
        private const val MAX_AGENT_TAGS = 16
        private const val MAX_AGENT_TAG_LENGTH = 64
    }
}
