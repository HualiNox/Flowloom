package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.execution.properties.ExecutionProperties
import com.mewrix.flowloom.core.script.HostFunction
import com.mewrix.flowloom.core.script.ScriptErrorCode
import com.mewrix.flowloom.core.script.ScriptSandboxEngine
import com.mewrix.flowloom.core.script.ScriptSandboxException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.scheduling.support.CronExpression
import org.springframework.scheduling.support.CronTrigger
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Core 异步编排与调度执行引擎基础：
 * - 基于 JDK Virtual Thread 执行脚本任务，支持毫秒级高频轮询、Cron 定时与事件触发；
 * - 内置全局并发信号量与单任务重叠策略（SKIP / ALLOW_PARALLEL）；
 * - 支持运行中任务精确取消（中断虚拟线程并强制中止 Rhino 沙箱执行）；
 * - 维护单任务有界执行历史与输出变更快照；
 * - 通过 [ExecutionHostContributor] 为 Agent RPC、状态存储等上层能力预留受控宿主扩展点。
 */
@Service
class ExecutionEngine private constructor(
    private val scriptSandboxEngine: ScriptSandboxEngine,
    private val properties: ExecutionProperties,
    private val contributorSupplier: () -> List<ExecutionHostContributor>
) : DisposableBean {

    @Autowired
    constructor(
        scriptSandboxEngine: ScriptSandboxEngine,
        properties: ExecutionProperties,
        contributorsProvider: ObjectProvider<ExecutionHostContributor>
    ) : this(
        scriptSandboxEngine = scriptSandboxEngine,
        properties = properties,
        contributorSupplier = {
            contributorsProvider.orderedStream().toList().sortedBy { it.order }
        }
    )

    constructor(
        scriptSandboxEngine: ScriptSandboxEngine,
        properties: ExecutionProperties = ExecutionProperties(),
        contributors: List<ExecutionHostContributor> = emptyList()
    ) : this(
        scriptSandboxEngine = scriptSandboxEngine,
        properties = properties,
        contributorSupplier = { contributors.sortedBy { it.order } }
    )

    private val log = LoggerFactory.getLogger(ExecutionEngine::class.java)
    private val shuttingDown = AtomicBoolean(false)
    private val registryLock = ReentrantLock()

    private val tasks = ConcurrentHashMap<String, TaskRuntime>()
    private val eventIndex = ConcurrentHashMap<String, MutableSet<String>>()
    private val activeRuns = ConcurrentHashMap<String, ActiveRunHandle>()
    private val runHistoryIndex = ConcurrentHashMap<String, ExecutionRun>()
    private val globalSemaphore = Semaphore(properties.maxConcurrentRuns)

    private val virtualExecutor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()
    private val scheduler: ThreadPoolTaskScheduler = ThreadPoolTaskScheduler().apply {
        poolSize = properties.schedulerPoolSize
        setThreadNamePrefix("flowloom-exec-sched-")
        setWaitForTasksToCompleteOnShutdown(false)
        initialize()
    }

    /**
     * 注册新任务；若 `id` 已存在则抛出 [ExecutionException]。
     */
    fun register(definition: TaskDefinition): TaskDefinition {
        validateDefinition(definition)
        registryLock.withLock {
            if (tasks.containsKey(definition.id)) {
                throw ExecutionException(
                    ExecutionErrorCode.TASK_ALREADY_EXISTS,
                    "Task already exists: ${definition.id}"
                )
            }
            val runtime = TaskRuntime(definition, properties.historyCapacityPerTask)
            tasks[definition.id] = runtime
            attachEventIndexLocked(definition)
            runtime.lock.withLock {
                scheduleTriggerLocked(runtime)
            }
            return definition
        }
    }

    /**
     * 注册或更新任务定义；若任务已存在则平滑重置其触发器，已启动的运行继续完成。
     */
    fun upsert(definition: TaskDefinition): TaskDefinition {
        validateDefinition(definition)
        registryLock.withLock {
            val existing = tasks[definition.id]
            if (existing == null) {
                val runtime = TaskRuntime(definition, properties.historyCapacityPerTask)
                tasks[definition.id] = runtime
                attachEventIndexLocked(definition)
                runtime.lock.withLock {
                    scheduleTriggerLocked(runtime)
                }
                return definition
            }

            val previous = existing.definition
            if (previous.trigger != definition.trigger) {
                detachEventIndexLocked(previous)
                attachEventIndexLocked(definition)
            }
            existing.lock.withLock {
                existing.definition = definition
                scheduleTriggerLocked(existing)
            }
            return definition
        }
    }

    /**
     * 注销任务并取消其后续调度触发；可选同时中断正在运行的实例。
     */
    fun unregister(taskId: String, cancelActive: Boolean = true): Boolean {
        val removedRuntime: TaskRuntime
        val activeRunIdsSnapshot: List<String>
        val historyIdsSnapshot: List<String>

        registryLock.withLock {
            removedRuntime = tasks.remove(taskId) ?: return false
            detachEventIndexLocked(removedRuntime.definition)
            removedRuntime.lock.withLock {
                removedRuntime.removed = true
                removedRuntime.scheduledFuture?.cancel(false)
                removedRuntime.scheduledFuture = null
                activeRunIdsSnapshot = removedRuntime.activeRunIds.toList()
                historyIdsSnapshot = removedRuntime.history.map { it.runId }
                removedRuntime.history.clear()
            }
        }

        historyIdsSnapshot.forEach { runHistoryIndex.remove(it) }
        if (cancelActive) {
            activeRunIdsSnapshot.forEach { cancelRun(it) }
        }
        return true
    }

    /**
     * 启用或禁用任务（禁用后将停止定时调度并忽略事件触发）。
     */
    fun setEnabled(taskId: String, enabled: Boolean): TaskDefinition {
        val runtime = tasks[taskId]
            ?: throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $taskId")
        runtime.lock.withLock {
            if (runtime.removed) {
                throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $taskId")
            }
            val current = runtime.definition
            if (current.enabled != enabled) {
                val updated = current.copy(enabled = enabled)
                runtime.definition = updated
                scheduleTriggerLocked(runtime)
            }
            return runtime.definition
        }
    }

    fun getTask(taskId: String): TaskDefinition? = tasks[taskId]?.definition

    fun listTasks(): List<TaskDefinition> = tasks.values.map { it.definition }.sortedBy { it.id }

    /**
     * 异步触发指定任务并立即返回运行句柄。
     */
    fun submitManual(
        taskId: String,
        extraBindings: Map<String, Any?> = emptyMap()
    ): ExecutionLaunch {
        val runtime = tasks[taskId]
            ?: throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $taskId")
        return dispatchRun(
            runtime = runtime,
            triggerSource = TriggerSource.MANUAL,
            extraBindings = extraBindings,
            chainDepth = 0,
            triggerEvent = null,
            failOnBusy = true
        ) ?: throw ExecutionException(
            ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT,
            "Unable to dispatch task $taskId"
        )
    }

    /**
     * 同步触发并等待任务执行完成。
     */
    fun executeManual(
        taskId: String,
        extraBindings: Map<String, Any?> = emptyMap()
    ): ExecutionRun {
        return submitManual(taskId, extraBindings).completion.get()
    }

    /**
     * 向事件总线发布事件，异步派发所有已启用的订阅任务。
     */
    fun publishEvent(
        eventType: String,
        payload: Map<String, Any?> = emptyMap()
    ): List<ExecutionLaunch> {
        if (eventType.isBlank()) {
            throw ExecutionException(ExecutionErrorCode.INVALID_TRIGGER, "Event type must not be blank")
        }
        return publishEventInternal(
            eventType = eventType,
            payload = payload,
            chainDepth = 0,
            sourceTaskId = null,
            sourceRunId = null
        )
    }

    /**
     * 取消正在运行或排队中的执行实例，并中断其虚拟线程以终止脚本沙箱。
     */
    fun cancelRun(runId: String): Boolean {
        val handle = activeRuns[runId] ?: return false
        handle.cancelled.set(true)
        handle.workerThread?.interrupt()
        handle.future?.cancel(true)
        return true
    }

    /**
     * 获取当前仍活跃的执行实例等待句柄。
     */
    fun awaitRun(runId: String): CompletableFuture<ExecutionRun>? = activeRuns[runId]?.completion

    /**
     * 查询单次执行记录（活跃运行优先，其次查近期历史索引）。
     */
    fun getRun(runId: String): ExecutionRun? {
        activeRuns[runId]?.let { return it.snapshotRun() }
        return runHistoryIndex[runId]
    }

    /**
     * 获取任务聚合运行快照。
     */
    fun getSnapshot(taskId: String): TaskSnapshot? {
        val runtime = tasks[taskId] ?: return null
        return runtime.lock.withLock { runtime.toSnapshotLocked() }
    }

    /**
     * 获取任务近期执行历史（由旧到新顺序）。
     */
    fun getHistory(taskId: String, limit: Int = properties.historyCapacityPerTask): List<ExecutionRun> {
        val runtime = tasks[taskId] ?: return emptyList()
        if (limit <= 0) {
            return emptyList()
        }
        return runtime.lock.withLock {
            val size = runtime.history.size
            if (size <= limit) {
                runtime.history.toList()
            } else {
                runtime.history.toList().takeLast(limit)
            }
        }
    }

    override fun destroy() {
        shuttingDown.set(true)
        tasks.values.forEach { runtime ->
            runtime.lock.withLock {
                runtime.scheduledFuture?.cancel(false)
                runtime.scheduledFuture = null
            }
        }
        activeRuns.values.forEach { handle ->
            handle.cancelled.set(true)
            handle.workerThread?.interrupt()
            handle.future?.cancel(true)
        }
        scheduler.shutdown()
        virtualExecutor.shutdownNow()
    }

    private fun validateDefinition(definition: TaskDefinition) {
        if (definition.id.isBlank()) {
            throw ExecutionException(ExecutionErrorCode.INVALID_TRIGGER, "Task id must not be blank")
        }
        if (definition.maxConcurrentRuns != null && definition.maxConcurrentRuns <= 0) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_TRIGGER,
                "maxConcurrentRuns must be positive for task ${definition.id}"
            )
        }
        when (val trigger = definition.trigger) {
            is TaskTrigger.Manual -> Unit
            is TaskTrigger.Interval -> {
                if (trigger.every.isNegative || trigger.every.isZero ||
                    trigger.every.toMillis() < properties.minIntervalMs
                ) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "Interval trigger period must be at least ${properties.minIntervalMs} ms"
                    )
                }
                if (trigger.initialDelay.isNegative) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "Interval trigger initialDelay must not be negative"
                    )
                }
            }

            is TaskTrigger.Cron -> {
                if (!CronExpression.isValidExpression(trigger.expression)) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "Invalid cron expression: ${trigger.expression}"
                    )
                }
                try {
                    ZoneId.of(trigger.zoneId)
                } catch (ex: Exception) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "Invalid time zone id: ${trigger.zoneId}",
                        ex
                    )
                }
            }

            is TaskTrigger.Event -> {
                if (trigger.eventType.isBlank()) {
                    throw ExecutionException(
                        ExecutionErrorCode.INVALID_TRIGGER,
                        "Event trigger eventType must not be blank"
                    )
                }
            }
        }

        val validation = scriptSandboxEngine.validate(
            source = definition.script,
            sourceName = "${definition.id}.js"
        )
        if (!validation.valid) {
            val location = if (validation.line != null && validation.column != null) {
                " (line ${validation.line}, col ${validation.column})"
            } else {
                ""
            }
            throw ExecutionException(
                ExecutionErrorCode.INVALID_SCRIPT,
                "Invalid script for task ${definition.id}$location: ${validation.errorMessage}"
            )
        }
    }

    private fun attachEventIndexLocked(definition: TaskDefinition) {
        val trigger = definition.trigger
        if (trigger is TaskTrigger.Event) {
            val set = eventIndex.computeIfAbsent(trigger.eventType) { ConcurrentHashMap.newKeySet() }
            set.add(definition.id)
        }
    }

    private fun detachEventIndexLocked(definition: TaskDefinition) {
        val trigger = definition.trigger
        if (trigger is TaskTrigger.Event) {
            val set = eventIndex[trigger.eventType] ?: return
            set.remove(definition.id)
            if (set.isEmpty()) {
                eventIndex.remove(trigger.eventType, set)
            }
        }
    }

    private fun scheduleTriggerLocked(runtime: TaskRuntime) {
        runtime.scheduledFuture?.cancel(false)
        runtime.scheduledFuture = null

        val definition = runtime.definition
        if (shuttingDown.get() || runtime.removed || !definition.enabled) {
            return
        }

        when (val trigger = definition.trigger) {
            is TaskTrigger.Manual, is TaskTrigger.Event -> Unit
            is TaskTrigger.Interval -> {
                val startTime = Instant.now().plus(trigger.initialDelay)
                runtime.scheduledFuture = scheduler.scheduleAtFixedRate(
                    { dispatchScheduled(definition.id) },
                    startTime,
                    trigger.every
                )
            }

            is TaskTrigger.Cron -> {
                val cronTrigger = CronTrigger(trigger.expression, ZoneId.of(trigger.zoneId))
                runtime.scheduledFuture = scheduler.schedule(
                    { dispatchScheduled(definition.id) },
                    cronTrigger
                )
            }
        }
    }

    private fun dispatchScheduled(taskId: String) {
        if (shuttingDown.get()) {
            return
        }
        val runtime = tasks[taskId] ?: return
        try {
            dispatchRun(
                runtime = runtime,
                triggerSource = TriggerSource.SCHEDULE,
                extraBindings = emptyMap(),
                chainDepth = 0,
                triggerEvent = null,
                failOnBusy = false
            )
        } catch (ex: Exception) {
            log.warn("Scheduled trigger dispatch failed for task '{}': {}", taskId, ex.message)
        }
    }

    private fun publishEventInternal(
        eventType: String,
        payload: Map<String, Any?>,
        chainDepth: Int,
        sourceTaskId: String?,
        sourceRunId: String?
    ): List<ExecutionLaunch> {
        if (shuttingDown.get()) {
            return emptyList()
        }
        val subscriberIds = eventIndex[eventType]?.toList().orEmpty()
        if (subscriberIds.isEmpty()) {
            return emptyList()
        }

        val event = ExecutionEvent(
            eventType = eventType,
            payload = payload,
            emittedAt = Instant.now(),
            sourceTaskId = sourceTaskId,
            sourceRunId = sourceRunId
        )

        val launches = ArrayList<ExecutionLaunch>(subscriberIds.size)
        for (subscriberId in subscriberIds) {
            val runtime = tasks[subscriberId] ?: continue
            val launch = dispatchRun(
                runtime = runtime,
                triggerSource = TriggerSource.EVENT,
                extraBindings = emptyMap(),
                chainDepth = chainDepth,
                triggerEvent = event,
                failOnBusy = false
            )
            if (launch != null) {
                launches.add(launch)
            }
        }
        return launches
    }

    private fun dispatchRun(
        runtime: TaskRuntime,
        triggerSource: TriggerSource,
        extraBindings: Map<String, Any?>,
        chainDepth: Int,
        triggerEvent: ExecutionEvent?,
        failOnBusy: Boolean
    ): ExecutionLaunch? {
        if (shuttingDown.get()) {
            if (failOnBusy) {
                throw ExecutionException(
                    ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT,
                    "Execution engine is shutting down"
                )
            }
            return null
        }

        if (chainDepth > properties.maxEventChainDepth) {
            throw ExecutionException(
                ExecutionErrorCode.EVENT_CHAIN_DEPTH_EXCEEDED,
                "Execution chain depth exceeds limit (${properties.maxEventChainDepth})"
            )
        }

        val definitionSnapshot: TaskDefinition
        val runId: String
        val startedAt = Instant.now()
        val handle: ActiveRunHandle

        runtime.lock.withLock {
            if (runtime.removed) {
                if (failOnBusy) {
                    throw ExecutionException(
                        ExecutionErrorCode.TASK_NOT_FOUND,
                        "Task not found: ${runtime.definition.id}"
                    )
                }
                return null
            }

            definitionSnapshot = runtime.definition
            if (!definitionSnapshot.enabled && triggerSource != TriggerSource.MANUAL) {
                if (triggerSource == TriggerSource.TASK_CALL) {
                    throw ExecutionException(
                        ExecutionErrorCode.TASK_DISABLED,
                        "Task is disabled: ${definitionSnapshot.id}"
                    )
                }
                return null
            }
            if (!definitionSnapshot.enabled && triggerSource == TriggerSource.MANUAL) {
                throw ExecutionException(
                    ExecutionErrorCode.TASK_DISABLED,
                    "Task is disabled: ${definitionSnapshot.id}"
                )
            }

            val perTaskLimit = when (definitionSnapshot.overlapPolicy) {
                OverlapPolicy.SKIP -> 1
                OverlapPolicy.ALLOW_PARALLEL ->
                    definitionSnapshot.maxConcurrentRuns ?: properties.defaultMaxConcurrentPerTask
            }
            if (runtime.activeRunIds.size >= perTaskLimit) {
                if (!failOnBusy) {
                    runtime.skippedRuns++
                    return null
                }
                val errorCode = if (definitionSnapshot.overlapPolicy == OverlapPolicy.SKIP) {
                    ExecutionErrorCode.TASK_ALREADY_RUNNING
                } else {
                    ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT
                }
                throw ExecutionException(
                    errorCode,
                    "Task ${definitionSnapshot.id} reached concurrency limit ($perTaskLimit)"
                )
            }

            if (!globalSemaphore.tryAcquire()) {
                if (!failOnBusy) {
                    runtime.skippedRuns++
                    return null
                }
                throw ExecutionException(
                    ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT,
                    "Global concurrency limit reached (${properties.maxConcurrentRuns})"
                )
            }

            runId = UUID.randomUUID().toString()
            val pendingRun = ExecutionRun(
                runId = runId,
                taskId = definitionSnapshot.id,
                triggerSource = triggerSource,
                status = ExecutionStatus.PENDING,
                startedAt = startedAt,
                chainDepth = chainDepth,
                triggerEvent = triggerEvent
            )
            handle = ActiveRunHandle(runId = runId, taskId = definitionSnapshot.id, initialRun = pendingRun)
            runtime.activeRunIds.add(runId)
            runtime.totalRuns++
            activeRuns[runId] = handle
        }

        try {
            val future = virtualExecutor.submit {
                runOnVirtualThread(
                    runtime = runtime,
                    definition = definitionSnapshot,
                    handle = handle,
                    triggerSource = triggerSource,
                    extraBindings = extraBindings,
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent,
                    startedAt = startedAt
                )
            }
            handle.future = future
        } catch (ex: RejectedExecutionException) {
            val failedRun = ExecutionRun(
                runId = runId,
                taskId = definitionSnapshot.id,
                triggerSource = triggerSource,
                status = ExecutionStatus.CANCELLED,
                startedAt = startedAt,
                finishedAt = Instant.now(),
                durationMs = 0L,
                errorCode = "EXECUTION_REJECTED",
                errorMessage = ex.message ?: "Execution rejected during shutdown",
                chainDepth = chainDepth,
                triggerEvent = triggerEvent
            )
            completeRun(runtime, handle, failedRun)
            if (failOnBusy) {
                throw ExecutionException(
                    ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT,
                    "Execution engine rejected submission for task ${definitionSnapshot.id}",
                    ex
                )
            }
            return null
        }

        return ExecutionLaunch(
            runId = runId,
            taskId = definitionSnapshot.id,
            completion = handle.completion
        )
    }

    private fun runOnVirtualThread(
        runtime: TaskRuntime,
        definition: TaskDefinition,
        handle: ActiveRunHandle,
        triggerSource: TriggerSource,
        extraBindings: Map<String, Any?>,
        chainDepth: Int,
        triggerEvent: ExecutionEvent?,
        startedAt: Instant
    ) {
        handle.workerThread = Thread.currentThread()
        handle.markRunning()

        val startNanos = System.nanoTime()
        var finalRun: ExecutionRun

        try {
            if (handle.cancelled.get() || Thread.interrupted()) {
                finalRun = cancelledRun(
                    handle.runId,
                    definition.id,
                    triggerSource,
                    startedAt,
                    startNanos,
                    chainDepth,
                    triggerEvent
                )
            } else {
                val execContext = ExecutionContext(
                    runId = handle.runId,
                    taskId = definition.id,
                    triggerSource = triggerSource,
                    chainDepth = chainDepth,
                    event = triggerEvent,
                    isCancelled = { handle.cancelled.get() }
                )

                val mergedBindings = LinkedHashMap<String, Any?>()
                mergedBindings.putAll(definition.defaultBindings)

                val mergedFunctions = LinkedHashMap<String, HostFunction>()
                for (contributor in contributorSupplier()) {
                    mergedBindings.putAll(contributor.contributeBindings(execContext))
                    mergedFunctions.putAll(contributor.contributeFunctions(execContext))
                }
                mergedBindings.putAll(extraBindings)

                val paramsMap = LinkedHashMap<String, Any?>()
                paramsMap.putAll(definition.defaultBindings)
                paramsMap.putAll(extraBindings)

                // 核心内置执行上下文、DSL 运行时参数与编排函数始终优先保留
                mergedBindings["execution"] = buildExecutionBinding(execContext)
                mergedBindings[WorkflowDslRuntime.BINDING_DSL_MODE] = WorkflowDslRuntime.MODE_EXECUTE
                mergedBindings[WorkflowDslRuntime.BINDING_PARAMS] = paramsMap
                mergedFunctions["emitEvent"] = buildEmitEventFunction(execContext)
                mergedFunctions["triggerTask"] = buildTriggerTaskFunction(execContext)

                val result = scriptSandboxEngine.execute(
                    source = definition.script,
                    bindings = mergedBindings,
                    hostFunctions = mergedFunctions,
                    limits = definition.limits,
                    sourceName = "${definition.id}.js",
                    preludes = listOf(WorkflowDslRuntime.DSL_PRELUDE)
                )

                if (handle.cancelled.get()) {
                    finalRun = cancelledRun(
                        runId = handle.runId,
                        taskId = definition.id,
                        triggerSource = triggerSource,
                        startedAt = startedAt,
                        startNanos = startNanos,
                        chainDepth = chainDepth,
                        triggerEvent = triggerEvent,
                        logs = result.logs
                    )
                } else {
                    val finishedAt = Instant.now()
                    val durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis()
                    finalRun = ExecutionRun(
                        runId = handle.runId,
                        taskId = definition.id,
                        triggerSource = triggerSource,
                        status = ExecutionStatus.SUCCEEDED,
                        startedAt = startedAt,
                        finishedAt = finishedAt,
                        durationMs = durationMs,
                        instructionsExecuted = result.instructionsExecuted,
                        output = result.value,
                        logs = result.logs,
                        chainDepth = chainDepth,
                        triggerEvent = triggerEvent
                    )
                }
            }
        } catch (ex: ScriptSandboxException) {
            val finishedAt = Instant.now()
            val durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis()
            if (handle.cancelled.get()) {
                finalRun = cancelledRun(
                    runId = handle.runId,
                    taskId = definition.id,
                    triggerSource = triggerSource,
                    startedAt = startedAt,
                    startNanos = startNanos,
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent,
                    logs = ex.logs
                )
            } else {
                val status = if (ex.errorCode == ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT) {
                    ExecutionStatus.TIMEOUT
                } else {
                    ExecutionStatus.FAILED
                }
                finalRun = ExecutionRun(
                    runId = handle.runId,
                    taskId = definition.id,
                    triggerSource = triggerSource,
                    status = status,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    durationMs = durationMs,
                    logs = ex.logs,
                    errorCode = ex.errorCode.getCode(),
                    errorMessage = ex.message,
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent
                )
            }
        } catch (ex: InterruptedException) {
            Thread.currentThread().interrupt()
            finalRun = cancelledRun(
                handle.runId,
                definition.id,
                triggerSource,
                startedAt,
                startNanos,
                chainDepth,
                triggerEvent
            )
        } catch (ex: Throwable) {
            if (handle.cancelled.get()) {
                finalRun = cancelledRun(
                    handle.runId,
                    definition.id,
                    triggerSource,
                    startedAt,
                    startNanos,
                    chainDepth,
                    triggerEvent
                )
            } else {
                val finishedAt = Instant.now()
                val durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis()
                val errCode = if (ex is ExecutionException) ex.errorCode.getCode() else "EXECUTION_INTERNAL_ERROR"
                finalRun = ExecutionRun(
                    runId = handle.runId,
                    taskId = definition.id,
                    triggerSource = triggerSource,
                    status = ExecutionStatus.FAILED,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    durationMs = durationMs,
                    errorCode = errCode,
                    errorMessage = ex.message ?: "Execution failed",
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent
                )
            }
        } finally {
            Thread.interrupted()
            handle.workerThread = null
        }

        completeRun(runtime, handle, finalRun)
    }

    private fun completeRun(
        runtime: TaskRuntime,
        handle: ActiveRunHandle,
        rawFinalRun: ExecutionRun
    ) {
        val persistedRun: ExecutionRun
        var evictedRunId: String? = null

        try {
            persistedRun = runtime.lock.withLock {
                runtime.activeRunIds.remove(handle.runId)

                val adjustedRun = if (rawFinalRun.status == ExecutionStatus.SUCCEEDED) {
                    val changed = !runtime.hasLastSucceededOutput || runtime.lastSucceededOutput != rawFinalRun.output
                    runtime.succeededRuns++
                    runtime.lastSucceededOutput = rawFinalRun.output
                    runtime.hasLastSucceededOutput = true
                    if (changed) {
                        runtime.lastChangedOutput = rawFinalRun.output
                        runtime.lastChangedAt = rawFinalRun.finishedAt
                    }
                    rawFinalRun.copy(outputChanged = changed)
                } else {
                    if (rawFinalRun.status == ExecutionStatus.CANCELLED) {
                        runtime.cancelledRuns++
                    } else {
                        runtime.failedRuns++
                    }
                    rawFinalRun
                }

                runtime.lastRun = adjustedRun
                if (!runtime.removed && properties.historyCapacityPerTask > 0) {
                    runtime.history.addLast(adjustedRun)
                    while (runtime.history.size > properties.historyCapacityPerTask) {
                        evictedRunId = runtime.history.removeFirst().runId
                    }
                }
                adjustedRun
            }

            if (evictedRunId != null) {
                runHistoryIndex.remove(evictedRunId)
            }
            if (!runtime.removed && properties.historyCapacityPerTask > 0) {
                runHistoryIndex[persistedRun.runId] = persistedRun
            }
        } finally {
            activeRuns.remove(handle.runId)
            globalSemaphore.release()
        }

        handle.completion.complete(persistedRun)
    }

    private fun cancelledRun(
        runId: String,
        taskId: String,
        triggerSource: TriggerSource,
        startedAt: Instant,
        startNanos: Long,
        chainDepth: Int,
        triggerEvent: ExecutionEvent?,
        logs: List<com.mewrix.flowloom.core.script.ScriptLogEntry> = emptyList()
    ): ExecutionRun {
        return ExecutionRun(
            runId = runId,
            taskId = taskId,
            triggerSource = triggerSource,
            status = ExecutionStatus.CANCELLED,
            startedAt = startedAt,
            finishedAt = Instant.now(),
            durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis(),
            logs = logs,
            errorCode = "EXECUTION_CANCELLED",
            errorMessage = "Execution was cancelled",
            chainDepth = chainDepth,
            triggerEvent = triggerEvent
        )
    }

    private fun buildExecutionBinding(context: ExecutionContext): Map<String, Any?> {
        return mapOf(
            "runId" to context.runId,
            "taskId" to context.taskId,
            "triggerSource" to context.triggerSource.name,
            "chainDepth" to context.chainDepth,
            "event" to context.event?.let { ev ->
                mapOf(
                    "eventType" to ev.eventType,
                    "payload" to ev.payload,
                    "emittedAt" to ev.emittedAt.toString(),
                    "sourceTaskId" to ev.sourceTaskId,
                    "sourceRunId" to ev.sourceRunId
                )
            }
        )
    }

    private fun buildEmitEventFunction(context: ExecutionContext): HostFunction {
        return HostFunction { args ->
            val eventType = args.firstOrNull()?.toString()
                ?: throw IllegalArgumentException("emitEvent(eventType, payload?) requires a non-empty eventType")
            if (eventType.isBlank()) {
                throw IllegalArgumentException("emitEvent eventType must not be blank")
            }
            val nextDepth = context.chainDepth + 1
            if (nextDepth > properties.maxEventChainDepth) {
                throw ExecutionException(
                    ExecutionErrorCode.EVENT_CHAIN_DEPTH_EXCEEDED,
                    "Event chain depth exceeds limit (${properties.maxEventChainDepth})"
                )
            }
            val payload = toStringKeyMap(args.getOrNull(1), "emitEvent payload")
            val launched = publishEventInternal(
                eventType = eventType,
                payload = payload,
                chainDepth = nextDepth,
                sourceTaskId = context.taskId,
                sourceRunId = context.runId
            )
            launched.size
        }
    }

    private fun buildTriggerTaskFunction(context: ExecutionContext): HostFunction {
        return HostFunction { args ->
            val targetTaskId = args.firstOrNull()?.toString()
                ?: throw IllegalArgumentException("triggerTask(taskId, bindings?) requires a taskId")
            if (targetTaskId.isBlank()) {
                throw IllegalArgumentException("triggerTask taskId must not be blank")
            }
            val nextDepth = context.chainDepth + 1
            if (nextDepth > properties.maxEventChainDepth) {
                throw ExecutionException(
                    ExecutionErrorCode.EVENT_CHAIN_DEPTH_EXCEEDED,
                    "Task call chain depth exceeds limit (${properties.maxEventChainDepth})"
                )
            }
            val targetRuntime = tasks[targetTaskId]
                ?: throw ExecutionException(
                    ExecutionErrorCode.TASK_NOT_FOUND,
                    "Target task not found: $targetTaskId"
                )
            val bindings = toStringKeyMap(args.getOrNull(1), "triggerTask bindings")
            val launch = dispatchRun(
                runtime = targetRuntime,
                triggerSource = TriggerSource.TASK_CALL,
                extraBindings = bindings,
                chainDepth = nextDepth,
                triggerEvent = null,
                failOnBusy = false
            )
            launch?.runId
        }
    }

    private fun toStringKeyMap(raw: Any?, label: String): Map<String, Any?> {
        if (raw == null) {
            return emptyMap()
        }
        val map = raw as? Map<*, *>
            ?: throw IllegalArgumentException("$label must be an object/map")
        val result = LinkedHashMap<String, Any?>(map.size)
        for ((k, v) in map) {
            if (k != null) {
                result[k.toString()] = v
            }
        }
        return result
    }

    private class ActiveRunHandle(
        val runId: String,
        val taskId: String,
        initialRun: ExecutionRun
    ) {
        val cancelled = AtomicBoolean(false)

        @Volatile
        var future: Future<*>? = null

        @Volatile
        var workerThread: Thread? = null

        @Volatile
        private var currentRun: ExecutionRun = initialRun
        val completion = CompletableFuture<ExecutionRun>()

        fun markRunning() {
            currentRun = currentRun.copy(status = ExecutionStatus.RUNNING)
        }

        fun snapshotRun(): ExecutionRun = currentRun
    }

    private class TaskRuntime(
        @Volatile var definition: TaskDefinition,
        historyCapacity: Int
    ) {
        val lock = ReentrantLock()
        var removed: Boolean = false
        var scheduledFuture: ScheduledFuture<*>? = null
        val activeRunIds = LinkedHashSet<String>()
        val history = ArrayDeque<ExecutionRun>(historyCapacity.coerceAtLeast(1))
        var totalRuns: Long = 0L
        var succeededRuns: Long = 0L
        var failedRuns: Long = 0L
        var cancelledRuns: Long = 0L
        var skippedRuns: Long = 0L
        var lastRun: ExecutionRun? = null
        var lastSucceededOutput: Any? = null
        var hasLastSucceededOutput: Boolean = false
        var lastChangedOutput: Any? = null
        var lastChangedAt: Instant? = null

        fun toSnapshotLocked(): TaskSnapshot {
            return TaskSnapshot(
                taskId = definition.id,
                enabled = definition.enabled,
                activeRuns = activeRunIds.size,
                totalRuns = totalRuns,
                succeededRuns = succeededRuns,
                failedRuns = failedRuns,
                cancelledRuns = cancelledRuns,
                skippedRuns = skippedRuns,
                lastRun = lastRun,
                lastSucceededOutput = lastSucceededOutput,
                lastChangedOutput = lastChangedOutput,
                lastChangedAt = lastChangedAt
            )
        }
    }
}
