package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.execution.dto.WorkflowStepSpecDto
import com.mewrix.flowloom.core.execution.persistence.RuntimeCountersSnapshot
import com.mewrix.flowloom.core.execution.persistence.WorkflowPersistenceService
import com.mewrix.flowloom.core.execution.properties.ExecutionProperties
import com.mewrix.flowloom.core.execution.variable.WorkflowVariableService
import com.mewrix.flowloom.core.script.HostFunction
import com.mewrix.flowloom.core.script.ScriptLogEntry
import com.mewrix.flowloom.core.script.ScriptSandboxEngine
import com.mewrix.flowloom.core.script.properties.ScriptSandboxProperties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.scheduling.support.CronExpression
import org.springframework.scheduling.support.CronTrigger
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
 * Core 异步编排与调度控制面引擎：
 * - 负责工作流定义注册、Cron / 间隔 / 事件触发调度、并发信号量与重叠策略控制；
 * - **严禁在 Core 本地执行用户工作流脚本**：所有工作流运行均强制解析目标执行 Agent（显式指定或默认执行设备），
 *   通过 [RemoteWorkflowExecutor] 经加密 WebSocket 下发至目标 Agent 沙箱执行；
 * - 支持运行中任务精确取消（下发 `workflow_cancel` 至远端 Agent 并中断等待虚拟线程）；
 * - 维护单任务有界内存执行历史 + 关系型数据库持久化存储，重启后自动恢复定义、统计计数与定时调度，并将中断运行对账为失败；
 * - 通过 [ExecutionHostContributor] 向远端 Agent 暴露受控控制面宿主 RPC 扩展点。
 */
@Service
class ExecutionEngine private constructor(
    private val scriptSandboxEngine: ScriptSandboxEngine,
    private val remoteWorkflowExecutor: RemoteWorkflowExecutor,
    private val properties: ExecutionProperties,
    private val sandboxProperties: ScriptSandboxProperties,
    private val objectMapper: ObjectMapper,
    private val persistenceService: WorkflowPersistenceService?,
    private val workflowVariableService: WorkflowVariableService?,
    private val contributorSupplier: () -> List<ExecutionHostContributor>
) : DisposableBean, ApplicationListener<ApplicationReadyEvent> {

    @Autowired
    constructor(
        scriptSandboxEngine: ScriptSandboxEngine,
        remoteWorkflowExecutor: RemoteWorkflowExecutor,
        properties: ExecutionProperties,
        sandboxProperties: ScriptSandboxProperties,
        objectMapper: ObjectMapper,
        contributorsProvider: ObjectProvider<ExecutionHostContributor>,
        persistenceServiceProvider: ObjectProvider<WorkflowPersistenceService>,
        workflowVariableServiceProvider: ObjectProvider<WorkflowVariableService>
    ) : this(
        scriptSandboxEngine = scriptSandboxEngine,
        remoteWorkflowExecutor = remoteWorkflowExecutor,
        properties = properties,
        sandboxProperties = sandboxProperties,
        objectMapper = objectMapper,
        persistenceService = persistenceServiceProvider.ifAvailable,
        workflowVariableService = workflowVariableServiceProvider.ifAvailable,
        contributorSupplier = {
            contributorsProvider.orderedStream().toList().sortedBy { it.order }
        }
    )

    constructor(
        scriptSandboxEngine: ScriptSandboxEngine,
        remoteWorkflowExecutor: RemoteWorkflowExecutor,
        properties: ExecutionProperties = ExecutionProperties(),
        sandboxProperties: ScriptSandboxProperties = ScriptSandboxProperties(),
        contributors: List<ExecutionHostContributor> = emptyList(),
        objectMapper: ObjectMapper = ObjectMapper(),
        persistenceService: WorkflowPersistenceService? = null,
        workflowVariableService: WorkflowVariableService? = null
    ) : this(
        scriptSandboxEngine = scriptSandboxEngine,
        remoteWorkflowExecutor = remoteWorkflowExecutor,
        properties = properties,
        sandboxProperties = sandboxProperties,
        objectMapper = objectMapper,
        persistenceService = persistenceService,
        workflowVariableService = workflowVariableService,
        contributorSupplier = { contributors.sortedBy { it.order } }
    )

    private val log = LoggerFactory.getLogger(ExecutionEngine::class.java)
    private val shuttingDown = AtomicBoolean(false)
    private val hydrated = AtomicBoolean(false)
    private val registryLock = ReentrantLock()

    private val tasks = ConcurrentHashMap<String, TaskRuntime>()
    private val eventIndex = ConcurrentHashMap<String, MutableSet<String>>()
    private val activeRuns = ConcurrentHashMap<String, ActiveRunHandle>()
    private val runHistoryIndex = ConcurrentHashMap<String, ExecutionRun>()
    private val runLogHistory = ConcurrentHashMap<String, List<StepLogChunk>>()
    private val runListeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(WorkflowRunStreamEvent) -> Unit>>()
    private val globalSemaphore = Semaphore(properties.maxConcurrentRuns)

    private val virtualExecutor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()
    private val logFlushExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "flowloom-workflow-log-flush").apply { isDaemon = true }
    }
    private val scheduler: ThreadPoolTaskScheduler = ThreadPoolTaskScheduler().apply {
        poolSize = properties.schedulerPoolSize
        setThreadNamePrefix("flowloom-exec-sched-")
        setWaitForTasksToCompleteOnShutdown(false)
        initialize()
    }

    override fun onApplicationEvent(event: ApplicationReadyEvent) {
        ensureHydrated()
    }

    /**
     * 延迟/启动阶段从数据库恢复工作流定义、累计统计与近期执行记录，并自动恢复已启用任务的定时调度。
     * 若引导尚未完成（数据库尚未配置），则静默跳过，待首次业务访问时再自动触发恢复。
     */
    private fun ensureHydrated() {
        val persistence = persistenceService ?: return
        if (hydrated.get() || !persistence.isAvailable()) {
            return
        }
        registryLock.withLock {
            if (hydrated.get() || !persistence.isAvailable()) {
                return
            }
            val records = runCatching {
                persistence.hydrate(properties.historyCapacityPerTask)
            }.onFailure { ex ->
                log.error("Failed to hydrate workflows from database: {}", ex.message, ex)
            }.getOrNull() ?: return

            for (record in records) {
                val def = record.definition
                if (tasks.containsKey(def.id)) {
                    continue
                }
                val runtime = TaskRuntime(def, properties.historyCapacityPerTask).apply {
                    nextRunNumber = record.counters.nextRunNumber
                    totalRuns = record.counters.totalRuns
                    succeededRuns = record.counters.succeededRuns
                    failedRuns = record.counters.failedRuns
                    cancelledRuns = record.counters.cancelledRuns
                    skippedRuns = record.counters.skippedRuns
                    hasLastSucceededOutput = record.counters.hasLastSucceededOutput
                    lastSucceededOutput = record.counters.lastSucceededOutput
                    lastChangedOutput = record.counters.lastChangedOutput
                    lastChangedAt = record.counters.lastChangedAt
                    lastRun = record.recentRuns.lastOrNull()
                    if (properties.historyCapacityPerTask > 0) {
                        val recentToCache = if (record.recentRuns.size > properties.historyCapacityPerTask) {
                            record.recentRuns.takeLast(properties.historyCapacityPerTask)
                        } else {
                            record.recentRuns
                        }
                        for (run in recentToCache) {
                            history.addLast(run)
                            runHistoryIndex[run.runId] = run
                        }
                    }
                }
                tasks[def.id] = runtime
                attachEventIndexLocked(def)
                runtime.lock.withLock {
                    scheduleTriggerLocked(runtime)
                }
            }
            hydrated.set(true)
            log.info("Hydrated {} workflow definition(s) from database", records.size)
        }
    }

    /**
     * 注册新任务；若 `id` 已存在则抛出 [ExecutionException]。
     */
    fun register(definition: TaskDefinition): TaskDefinition {
        ensureHydrated()
        validateDefinition(definition)
        registryLock.withLock {
            if (tasks.containsKey(definition.id)) {
                throw ExecutionException(
                    ExecutionErrorCode.TASK_ALREADY_EXISTS,
                    "Task already exists: ${definition.id}"
                )
            }
            persistenceService?.saveDefinition(definition)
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
        ensureHydrated()
        validateDefinition(definition)
        registryLock.withLock {
            persistenceService?.saveDefinition(definition)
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
        ensureHydrated()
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
            persistenceService?.deleteDefinition(taskId)
        }

        runCatching { workflowVariableService?.deleteByWorkflowId(taskId) }
            .onFailure { ex -> log.warn("Failed to delete workflow variables for task '{}': {}", taskId, ex.message) }

        historyIdsSnapshot.forEach {
            runHistoryIndex.remove(it)
            runLogHistory.remove(it)
        }
        if (cancelActive) {
            activeRunIdsSnapshot.forEach { cancelRun(it) }
        }
        return true
    }

    /**
     * 启用或禁用任务（禁用后将停止定时调度并忽略事件触发）。
     */
    fun setEnabled(taskId: String, enabled: Boolean): TaskDefinition {
        ensureHydrated()
        val runtime = tasks[taskId]
            ?: throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $taskId")
        runtime.lock.withLock {
            if (runtime.removed) {
                throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $taskId")
            }
            val current = runtime.definition
            if (current.enabled != enabled) {
                persistenceService?.updateEnabled(taskId, enabled)
                val updated = current.copy(enabled = enabled)
                runtime.definition = updated
                scheduleTriggerLocked(runtime)
            }
            return runtime.definition
        }
    }

    fun getTask(taskId: String): TaskDefinition? {
        ensureHydrated()
        return tasks[taskId]?.definition
    }

    fun listTasks(): List<TaskDefinition> {
        ensureHydrated()
        return tasks.values.map { it.definition }.sortedBy { it.id }
    }

    /**
     * 异步触发指定任务并立即返回运行句柄。
     * 手动触发会在派发前校验目标执行设备是否已配置且在线，不满足时直接失败，绝不回退 Core 本地执行。
     */
    fun submitManual(
        taskId: String,
        extraBindings: Map<String, Any?> = emptyMap(),
        envOverrides: Map<String, String> = emptyMap(),
        agentIdOverride: String? = null,
        agentTagsOverride: List<String>? = null,
        message: String? = null
    ): ExecutionLaunch {
        ensureHydrated()
        val normalizedEnvOverrides = workflowVariableService?.normalizeAndValidateEnvOverrides(envOverrides) ?: envOverrides
        val runtime = tasks[taskId]
            ?: throw ExecutionException(ExecutionErrorCode.TASK_NOT_FOUND, "Task not found: $taskId")
        return dispatchRun(
            runtime = runtime,
            triggerSource = TriggerSource.MANUAL,
            extraBindings = extraBindings,
            envOverrides = normalizedEnvOverrides,
            chainDepth = 0,
            triggerEvent = null,
            failOnBusy = true,
            agentIdOverride = agentIdOverride,
            agentTagsOverride = agentTagsOverride,
            message = message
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
        extraBindings: Map<String, Any?> = emptyMap(),
        envOverrides: Map<String, String> = emptyMap(),
        agentIdOverride: String? = null,
        agentTagsOverride: List<String>? = null,
        message: String? = null
    ): ExecutionRun {
        return submitManual(taskId, extraBindings, envOverrides, agentIdOverride, agentTagsOverride, message).completion.get()
    }

    /**
     * 向事件总线发布事件，异步派发所有已启用的订阅任务。
     */
    fun publishEvent(
        eventType: String,
        payload: Map<String, Any?> = emptyMap()
    ): List<ExecutionLaunch> {
        ensureHydrated()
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
     * 取消正在运行或排队中的执行实例，向远端 Agent 下发取消指令并中断等待虚拟线程。
     */
    fun cancelRun(runId: String): Boolean {
        val handle = activeRuns[runId] ?: return false
        handle.cancelled.set(true)
        remoteWorkflowExecutor.cancel(runId, "cancelled")
        handle.workerThread?.interrupt()
        handle.future?.cancel(true)
        return true
    }

    /**
     * 获取当前仍活跃的执行实例等待句柄。
     */
    fun awaitRun(runId: String): CompletableFuture<ExecutionRun>? = activeRuns[runId]?.completion

    /**
     * 查询单次执行记录（活跃运行优先，其次查近期内存索引，最后回退查询持久化数据库）。
     */
    fun getRun(runId: String): ExecutionRun? {
        ensureHydrated()
        activeRuns[runId]?.let { return it.snapshotRun() }
        runHistoryIndex[runId]?.let { return it }
        return runCatching { persistenceService?.findRun(runId) }
            .onFailure { ex -> log.warn("Failed to query run '{}' from database: {}", runId, ex.message) }
            .getOrNull()
    }

    /**
     * 查询单次执行的步骤级流式终端日志分片（支持按 `afterSeq` 增量拉取与按 `stepIndex` 过滤）。
     */
    fun getRunLogs(
        runId: String,
        afterSeq: Long = 0L,
        stepIndex: Int? = null
    ): List<StepLogChunk>? {
        ensureHydrated()
        activeRuns[runId]?.let { return it.snapshotLogs(afterSeq, stepIndex) }
        runLogHistory[runId]?.let { cached ->
            return cached.filter { chunk ->
                chunk.seq > afterSeq && (stepIndex == null || chunk.stepIndex == stepIndex)
            }
        }
        val persistence = persistenceService
        if (persistence != null && persistence.isAvailable()) {
            return runCatching { persistence.findRunLogs(runId, afterSeq, stepIndex) }
                .onFailure { ex -> log.warn("Failed to query logs for run '{}' from database: {}", runId, ex.message) }
                .getOrNull()
        }
        if (!runHistoryIndex.containsKey(runId)) {
            return null
        }
        return emptyList()
    }

    /**
     * 订阅单次执行的实时步骤进展与终端日志流；若运行不存在返回 `null`。
     */
    fun subscribeRun(
        runId: String,
        listener: (WorkflowRunStreamEvent) -> Unit
    ): AutoCloseable? {
        ensureHydrated()
        val active = activeRuns[runId]
        if (active == null) {
            val historicalRun = getRun(runId) ?: return null
            val historicalLogs = getRunLogs(runId, 0L, null).orEmpty()
            listener(WorkflowRunStreamEvent.Snapshot(historicalRun, historicalLogs))
            listener(WorkflowRunStreamEvent.Done(historicalRun))
            return AutoCloseable { }
        }

        val listeners = runListeners.computeIfAbsent(runId) { CopyOnWriteArrayList() }
        listeners.add(listener)

        val rechecked = activeRuns[runId]
        if (rechecked == null) {
            removeRunListener(runId, listener)
            val historicalRun = getRun(runId) ?: return null
            val historicalLogs = getRunLogs(runId, 0L, null).orEmpty()
            listener(WorkflowRunStreamEvent.Snapshot(historicalRun, historicalLogs))
            listener(WorkflowRunStreamEvent.Done(historicalRun))
            return AutoCloseable { }
        }

        val (runSnapshot, logsSnapshot) = rechecked.snapshotWithLogs()
        listener(WorkflowRunStreamEvent.Snapshot(runSnapshot, logsSnapshot))
        return AutoCloseable { removeRunListener(runId, listener) }
    }

    /**
     * 获取任务聚合运行快照。
     */
    fun getSnapshot(taskId: String): TaskSnapshot? {
        ensureHydrated()
        val runtime = tasks[taskId] ?: return null
        return runtime.lock.withLock {
            val activeList = runtime.activeRunIds.mapNotNull { activeRuns[it]?.snapshotRun() }
                .sortedBy { it.runNumber }
            runtime.toSnapshotLocked(activeList)
        }
    }

    /**
     * 获取任务近期执行历史（包含活跃中的运行，按递增构建号由旧到新顺序；超出内存容量时自动回查数据库）。
     */
    fun getHistory(taskId: String, limit: Int = properties.historyCapacityPerTask): List<ExecutionRun> {
        ensureHydrated()
        val runtime = tasks[taskId] ?: return emptyList()
        if (limit <= 0) {
            return emptyList()
        }
        val (inMemoryCombined, activeMap, inMemoryEnough) = runtime.lock.withLock {
            val activeList = runtime.activeRunIds.mapNotNull { activeRuns[it]?.snapshotRun() }
                .sortedBy { it.runNumber }
            val activeById = activeList.associateBy { it.runId }
            val combined = ArrayList<ExecutionRun>(runtime.history.size + activeList.size)
            combined.addAll(runtime.history)
            combined.addAll(activeList)
            val enough = limit <= combined.size || combined.size < properties.historyCapacityPerTask
            Triple(combined, activeById, enough)
        }

        val persistence = persistenceService
        if (!inMemoryEnough && persistence != null && persistence.isAvailable()) {
            val dbRuns = runCatching { persistence.findHistory(taskId, limit) }
                .onFailure { ex ->
                    log.warn(
                        "Failed to query history for task '{}' from database: {}",
                        taskId,
                        ex.message
                    )
                }
                .getOrNull()
            if (dbRuns != null) {
                val mergedById = LinkedHashMap<String, ExecutionRun>(dbRuns.size + activeMap.size)
                for (run in dbRuns) {
                    mergedById[run.runId] = activeMap[run.runId] ?: run
                }
                for ((runId, activeRun) in activeMap) {
                    mergedById.putIfAbsent(runId, activeRun)
                }
                val sorted = mergedById.values.sortedBy { it.runNumber }
                return if (sorted.size <= limit) sorted else sorted.takeLast(limit)
            }
        }

        return if (inMemoryCombined.size <= limit) {
            inMemoryCombined
        } else {
            inMemoryCombined.takeLast(limit)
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
            remoteWorkflowExecutor.cancel(handle.runId, "core_shutdown")
            handle.workerThread?.interrupt()
            handle.future?.cancel(true)
        }
        scheduler.shutdown()
        virtualExecutor.shutdownNow()
        logFlushExecutor.shutdown()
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

        // 仅做静态语法校验，不执行任何用户脚本逻辑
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
        envOverrides: Map<String, String> = emptyMap(),
        chainDepth: Int,
        triggerEvent: ExecutionEvent?,
        failOnBusy: Boolean,
        agentIdOverride: String? = null,
        agentTagsOverride: List<String>? = null,
        message: String? = null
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

        val normalizedMessage = message?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_RUN_MESSAGE_CHARS)
        val explicitOverrideId = agentIdOverride?.trim()?.takeIf { it.isNotEmpty() }
        val explicitOverrideTags = normalizeAgentTags(agentTagsOverride)
        val requestedAgentId: String?
        val requestedAgentTags: List<String>
        when {
            explicitOverrideId != null -> {
                requestedAgentId = explicitOverrideId
                requestedAgentTags = emptyList()
            }

            explicitOverrideTags.isNotEmpty() -> {
                requestedAgentId = null
                requestedAgentTags = explicitOverrideTags
            }

            else -> {
                val defAgentId = runtime.definition.agentId?.trim()?.takeIf { it.isNotEmpty() }
                requestedAgentId = defAgentId
                requestedAgentTags = if (defAgentId != null) {
                    emptyList()
                } else {
                    normalizeAgentTags(runtime.definition.agentTags)
                }
            }
        }

        // 手动触发时先校验目标 Agent 或标签队列可用性，不满足时快速返回明确错误，不占用并发槽位
        val preResolvedTarget = if (failOnBusy) {
            remoteWorkflowExecutor.resolveTarget(requestedAgentId, requestedAgentTags)
        } else {
            null
        }

        val definitionSnapshot: TaskDefinition
        val runId: String
        val runNumber: Long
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
                    runCatching { persistenceService?.incrementSkippedRuns(definitionSnapshot.id) }
                        .onFailure { ex ->
                            log.warn(
                                "Failed to persist skippedRuns for '{}': {}",
                                definitionSnapshot.id,
                                ex.message
                            )
                        }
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
                    runCatching { persistenceService?.incrementSkippedRuns(definitionSnapshot.id) }
                        .onFailure { ex ->
                            log.warn(
                                "Failed to persist skippedRuns for '{}': {}",
                                definitionSnapshot.id,
                                ex.message
                            )
                        }
                    return null
                }
                throw ExecutionException(
                    ExecutionErrorCode.EXECUTION_CONCURRENCY_LIMIT,
                    "Global concurrency limit reached (${properties.maxConcurrentRuns})"
                )
            }

            runId = UUID.randomUUID().toString()
            runNumber = ++runtime.nextRunNumber
            val pendingRun = ExecutionRun(
                runId = runId,
                taskId = definitionSnapshot.id,
                runNumber = runNumber,
                message = normalizedMessage,
                agentId = preResolvedTarget?.agentId ?: requestedAgentId,
                agentHostname = preResolvedTarget?.hostname,
                agentTags = requestedAgentTags,
                triggerSource = triggerSource,
                status = ExecutionStatus.PENDING,
                startedAt = startedAt,
                chainDepth = chainDepth,
                triggerEvent = triggerEvent
            )
            handle = ActiveRunHandle(
                runId = runId,
                taskId = definitionSnapshot.id,
                initialRun = pendingRun,
                stepDepsByIndex = parseStepDependencies(definitionSnapshot)
            )
            runtime.activeRunIds.add(runId)
            runtime.totalRuns++
            activeRuns[runId] = handle

            val countersSnapshot = runtime.toCountersSnapshotLocked()
            runCatching { persistenceService?.saveRunDispatched(pendingRun, countersSnapshot) }
                .onFailure { ex -> log.warn("Failed to persist dispatched run '{}': {}", runId, ex.message) }
        }

        try {
            val future = virtualExecutor.submit {
                runOnVirtualThread(
                    runtime = runtime,
                    definition = definitionSnapshot,
                    handle = handle,
                    runNumber = runNumber,
                    message = normalizedMessage,
                    triggerSource = triggerSource,
                    extraBindings = extraBindings,
                    envOverrides = envOverrides,
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent,
                    startedAt = startedAt,
                    preResolvedTarget = preResolvedTarget,
                    requestedAgentId = requestedAgentId,
                    requestedAgentTags = requestedAgentTags
                )
            }
            handle.future = future
        } catch (ex: RejectedExecutionException) {
            val failedRun = ExecutionRun(
                runId = runId,
                taskId = definitionSnapshot.id,
                runNumber = runNumber,
                message = normalizedMessage,
                agentId = preResolvedTarget?.agentId ?: requestedAgentId,
                agentHostname = preResolvedTarget?.hostname,
                agentTags = requestedAgentTags,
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
            runNumber = runNumber,
            completion = handle.completion
        )
    }

    private fun runOnVirtualThread(
        runtime: TaskRuntime,
        definition: TaskDefinition,
        handle: ActiveRunHandle,
        runNumber: Long,
        message: String?,
        triggerSource: TriggerSource,
        extraBindings: Map<String, Any?>,
        envOverrides: Map<String, String> = emptyMap(),
        chainDepth: Int,
        triggerEvent: ExecutionEvent?,
        startedAt: Instant,
        preResolvedTarget: ResolvedExecutionTarget?,
        requestedAgentId: String?,
        requestedAgentTags: List<String>
    ) {
        handle.workerThread = Thread.currentThread()
        val initialRunning = handle.markRunning(
            preResolvedTarget?.agentId ?: requestedAgentId,
            preResolvedTarget?.hostname
        )
        notifyRunListeners(handle.runId, WorkflowRunStreamEvent.StepUpdate(initialRunning))

        val startNanos = System.nanoTime()
        var resolvedAgentId: String? = preResolvedTarget?.agentId ?: requestedAgentId
        var resolvedHostname: String? = preResolvedTarget?.hostname
        var finalRun: ExecutionRun

        try {
            if (handle.cancelled.get() || Thread.interrupted()) {
                finalRun = cancelledRun(
                    runId = handle.runId,
                    taskId = definition.id,
                    runNumber = runNumber,
                    message = message,
                    agentId = resolvedAgentId,
                    agentHostname = resolvedHostname,
                    agentTags = requestedAgentTags,
                    triggerSource = triggerSource,
                    startedAt = startedAt,
                    startNanos = startNanos,
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent
                )
            } else {
                val resolvedTarget = preResolvedTarget ?: remoteWorkflowExecutor.resolveTarget(
                    requestedAgentId = requestedAgentId,
                    requestedTags = requestedAgentTags
                )
                val targetAgentId = resolvedTarget.agentId
                resolvedAgentId = targetAgentId
                resolvedHostname = resolvedTarget.hostname
                val resolvedRunning = handle.markRunning(targetAgentId, resolvedHostname)
                notifyRunListeners(handle.runId, WorkflowRunStreamEvent.StepUpdate(resolvedRunning))
                if (!runtime.removed) {
                    runCatching { persistenceService?.saveRunState(resolvedRunning) }
                        .onFailure { ex ->
                            log.warn(
                                "Failed to persist RUNNING state for '{}': {}",
                                handle.runId,
                                ex.message
                            )
                        }
                }

                val execContext = ExecutionContext(
                    runId = handle.runId,
                    taskId = definition.id,
                    runNumber = runNumber,
                    message = message,
                    agentId = targetAgentId,
                    agentTags = requestedAgentTags,
                    triggerSource = triggerSource,
                    chainDepth = chainDepth,
                    event = triggerEvent,
                    isCancelled = { handle.cancelled.get() }
                )

                val plainBindings = LinkedHashMap<String, Any?>()
                plainBindings.putAll(definition.defaultBindings)

                val hostTargets = LinkedHashMap<String, MutableMap<String, HostFunction>>()
                val enabledHosts = linkedSetOf("shell", "fetch")

                for (contributor in contributorSupplier()) {
                    val contributedBindings = contributor.contributeBindings(execContext)
                    for ((key, value) in contributedBindings) {
                        val fnMap = extractHostFunctionMap(value)
                        if (fnMap != null) {
                            enabledHosts.add(key)
                            hostTargets.computeIfAbsent(key) { LinkedHashMap() }.putAll(fnMap)
                        } else {
                            plainBindings[key] = value
                        }
                    }

                    val contributedFunctions = contributor.contributeFunctions(execContext)
                    if (contributedFunctions.isNotEmpty()) {
                        hostTargets.computeIfAbsent("core") { LinkedHashMap() }.putAll(contributedFunctions)
                    }
                }
                plainBindings.putAll(extraBindings)

                val paramsMap = LinkedHashMap<String, Any?>()
                paramsMap.putAll(definition.defaultBindings)
                paramsMap.putAll(extraBindings)

                val coreFunctions = hostTargets.computeIfAbsent("core") { LinkedHashMap() }
                coreFunctions["emitEvent"] = buildEmitEventFunction(execContext)
                coreFunctions["triggerTask"] = buildTriggerTaskFunction(execContext)

                val effectiveTimeoutMs = (
                        definition.limits?.timeout?.toMillis()
                            ?: maxOf(sandboxProperties.executionTimeout.toMillis(), DEFAULT_REMOTE_TIMEOUT_MS)
                        ).coerceIn(MIN_REMOTE_TIMEOUT_MS, MAX_REMOTE_TIMEOUT_MS)

                val effectiveMaxInstructions = (
                        definition.limits?.maxInstructions ?: sandboxProperties.maxInstructions
                        ).coerceIn(MIN_REMOTE_INSTRUCTIONS, MAX_REMOTE_INSTRUCTIONS)

                val effectiveEnv = workflowVariableService?.resolveEffectiveEnv(definition.id, envOverrides)
                    ?: envOverrides

                val remoteResult = remoteWorkflowExecutor.execute(
                    RemoteWorkflowExecutionRequest(
                        runId = handle.runId,
                        taskId = definition.id,
                        agentId = targetAgentId,
                        script = definition.script,
                        prelude = WorkflowDslRuntime.DSL_PRELUDE.source,
                        sourceName = "${definition.id}.js",
                        timeoutMs = effectiveTimeoutMs,
                        maxInstructions = effectiveMaxInstructions,
                        execution = buildExecutionBinding(execContext, definition.name, resolvedHostname),
                        params = paramsMap,
                        bindings = plainBindings,
                        env = effectiveEnv,
                        enabledHosts = enabledHosts.toList(),
                        hostTargets = hostTargets,
                        onStepBegin = { index, name, attempt ->
                            val updated = handle.onStepBegin(index, name, attempt)
                            notifyRunListeners(handle.runId, WorkflowRunStreamEvent.StepUpdate(updated))
                        },
                        onStepEnd = { index, name, status, attempts, output, errorMessage ->
                            val summary = serializeStepOutput(output)
                            val truncatedErr = errorMessage?.take(MAX_STEP_ERROR_CHARS)
                            val updated = handle.onStepEnd(index, name, status, attempts, summary, truncatedErr)
                            notifyRunListeners(handle.runId, WorkflowRunStreamEvent.StepUpdate(updated))
                            scheduleAsyncLogFlush(runtime, handle)
                        },
                        onLogChunk = { stepIndex, stream, text, timestamp ->
                            val chunk = handle.appendLogChunk(stepIndex, stream, text, timestamp)
                            if (chunk != null) {
                                notifyRunListeners(handle.runId, WorkflowRunStreamEvent.LogChunk(chunk))
                                if (chunk.seq % LOG_FLUSH_CHUNK_INTERVAL == 0L) {
                                    scheduleAsyncLogFlush(runtime, handle)
                                }
                            }
                        }
                    )
                )

                val finishedAt = Instant.now()
                val durationMs = remoteResult.durationMs
                    ?: Duration.ofNanos(System.nanoTime() - startNanos).toMillis()

                if (handle.cancelled.get() || remoteResult.status == ExecutionStatus.CANCELLED) {
                    val steps = handle.finalizeSteps(ExecutionStatus.CANCELLED, "Execution was cancelled")
                    finalRun = cancelledRun(
                        runId = handle.runId,
                        taskId = definition.id,
                        runNumber = runNumber,
                        message = message,
                        agentId = resolvedAgentId,
                        agentHostname = resolvedHostname,
                        agentTags = requestedAgentTags,
                        triggerSource = triggerSource,
                        startedAt = startedAt,
                        startNanos = startNanos,
                        chainDepth = chainDepth,
                        triggerEvent = triggerEvent,
                        logs = remoteResult.logs,
                        steps = steps
                    )
                } else if (remoteResult.status == ExecutionStatus.SUCCEEDED) {
                    val steps = handle.finalizeSteps(ExecutionStatus.SUCCEEDED, null)
                    finalRun = ExecutionRun(
                        runId = handle.runId,
                        taskId = definition.id,
                        runNumber = runNumber,
                        message = message,
                        agentId = resolvedAgentId,
                        agentHostname = resolvedHostname,
                        agentTags = requestedAgentTags,
                        triggerSource = triggerSource,
                        status = ExecutionStatus.SUCCEEDED,
                        startedAt = startedAt,
                        finishedAt = finishedAt,
                        durationMs = durationMs,
                        instructionsExecuted = remoteResult.instructionsExecuted,
                        output = remoteResult.output,
                        logs = remoteResult.logs,
                        steps = steps,
                        chainDepth = chainDepth,
                        triggerEvent = triggerEvent
                    )
                } else {
                    val status = if (remoteResult.status == ExecutionStatus.TIMEOUT) {
                        ExecutionStatus.TIMEOUT
                    } else {
                        ExecutionStatus.FAILED
                    }
                    val errMsg = remoteResult.errorMessage ?: "Workflow execution failed on agent"
                    val steps = handle.finalizeSteps(status, errMsg)
                    finalRun = ExecutionRun(
                        runId = handle.runId,
                        taskId = definition.id,
                        runNumber = runNumber,
                        message = message,
                        agentId = resolvedAgentId,
                        agentHostname = resolvedHostname,
                        agentTags = requestedAgentTags,
                        triggerSource = triggerSource,
                        status = status,
                        startedAt = startedAt,
                        finishedAt = finishedAt,
                        durationMs = durationMs,
                        instructionsExecuted = remoteResult.instructionsExecuted,
                        logs = remoteResult.logs,
                        steps = steps,
                        errorCode = remoteResult.errorCode ?: "SCRIPT_RUNTIME_ERROR",
                        errorMessage = errMsg,
                        chainDepth = chainDepth,
                        triggerEvent = triggerEvent
                    )
                }
            }
        } catch (ex: InterruptedException) {
            Thread.currentThread().interrupt()
            val steps = handle.finalizeSteps(ExecutionStatus.CANCELLED, "Execution was cancelled")
            finalRun = cancelledRun(
                runId = handle.runId,
                taskId = definition.id,
                runNumber = runNumber,
                message = message,
                agentId = resolvedAgentId,
                agentHostname = resolvedHostname,
                agentTags = requestedAgentTags,
                triggerSource = triggerSource,
                startedAt = startedAt,
                startNanos = startNanos,
                chainDepth = chainDepth,
                triggerEvent = triggerEvent,
                steps = steps
            )
        } catch (ex: Throwable) {
            if (handle.cancelled.get()) {
                val steps = handle.finalizeSteps(ExecutionStatus.CANCELLED, "Execution was cancelled")
                finalRun = cancelledRun(
                    runId = handle.runId,
                    taskId = definition.id,
                    runNumber = runNumber,
                    message = message,
                    agentId = resolvedAgentId,
                    agentHostname = resolvedHostname,
                    agentTags = requestedAgentTags,
                    triggerSource = triggerSource,
                    startedAt = startedAt,
                    startNanos = startNanos,
                    chainDepth = chainDepth,
                    triggerEvent = triggerEvent,
                    steps = steps
                )
            } else {
                val finishedAt = Instant.now()
                val durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis()
                val errCode = if (ex is ExecutionException) ex.errorCode.getCode() else "EXECUTION_INTERNAL_ERROR"
                val errMsg = ex.message ?: "Execution failed"
                val steps = handle.finalizeSteps(ExecutionStatus.FAILED, errMsg)
                finalRun = ExecutionRun(
                    runId = handle.runId,
                    taskId = definition.id,
                    runNumber = runNumber,
                    message = message,
                    agentId = resolvedAgentId,
                    agentHostname = resolvedHostname,
                    agentTags = requestedAgentTags,
                    triggerSource = triggerSource,
                    status = ExecutionStatus.FAILED,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    durationMs = durationMs,
                    steps = steps,
                    errorCode = errCode,
                    errorMessage = errMsg,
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

    private fun scheduleAsyncLogFlush(runtime: TaskRuntime, handle: ActiveRunHandle) {
        val persistence = persistenceService ?: return
        if (shuttingDown.get() || runtime.removed || !persistence.isAvailable()) {
            return
        }
        if (!handle.logFlushPending.compareAndSet(false, true)) {
            return
        }
        runCatching {
            logFlushExecutor.submit {
                handle.logFlushPending.set(false)
                if (shuttingDown.get() || runtime.removed) {
                    return@submit
                }
                val pending = handle.snapshotUnflushedLogs()
                if (pending.isEmpty()) {
                    return@submit
                }
                runCatching {
                    persistence.flushLogChunks(handle.runId, pending)
                    handle.markLogsFlushed(pending.last().seq)
                }.onFailure { ex ->
                    log.debug("Best-effort async log flush skipped for run '{}': {}", handle.runId, ex.message)
                }
            }
        }.onFailure {
            handle.logFlushPending.set(false)
        }
    }

    private fun extractHostFunctionMap(value: Any?): Map<String, HostFunction>? {
        val rawMap = value as? Map<*, *> ?: return null
        if (rawMap.isEmpty()) {
            return null
        }
        val result = LinkedHashMap<String, HostFunction>(rawMap.size)
        for ((k, v) in rawMap) {
            val key = k?.toString() ?: return null
            val fn = v as? HostFunction ?: return null
            result[key] = fn
        }
        return result
    }

    private fun completeRun(
        runtime: TaskRuntime,
        handle: ActiveRunHandle,
        rawFinalRun: ExecutionRun
    ) {
        val persistedRun: ExecutionRun
        val finalLogs = handle.snapshotAllLogs()
        val evictedRunIds = ArrayList<String>()
        var skipDbLogs = false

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
                        evictedRunIds.add(runtime.history.removeFirst().runId)
                    }
                }
                if (runtime.removed) {
                    skipDbLogs = true
                } else {
                    val countersSnapshot = runtime.toCountersSnapshotLocked()
                    runCatching { persistenceService?.saveRunCompletedMetadata(adjustedRun, countersSnapshot) }
                        .onFailure { ex ->
                            log.error(
                                "Failed to persist completion metadata for run '{}': {}",
                                handle.runId,
                                ex.message,
                                ex
                            )
                        }
                }
                adjustedRun
            }

            if (!skipDbLogs) {
                val remainingLogs = handle.snapshotUnflushedLogs()
                if (remainingLogs.isNotEmpty()) {
                    runCatching {
                        persistenceService?.flushLogChunks(handle.runId, remainingLogs)
                        handle.markLogsFlushed(remainingLogs.last().seq)
                    }.onFailure { ex ->
                        log.warn("Failed to flush terminal log chunks for run '{}': {}", handle.runId, ex.message)
                    }
                }
            }

            for (evictedId in evictedRunIds) {
                runHistoryIndex.remove(evictedId)
                runLogHistory.remove(evictedId)
            }
            if (!runtime.removed && properties.historyCapacityPerTask > 0) {
                runHistoryIndex[persistedRun.runId] = persistedRun
                runLogHistory[persistedRun.runId] = finalLogs
            }
        } finally {
            activeRuns.remove(handle.runId)
            globalSemaphore.release()
        }

        notifyRunListenersDone(handle.runId, persistedRun)
        handle.completion.complete(persistedRun)
    }

    private fun cancelledRun(
        runId: String,
        taskId: String,
        runNumber: Long,
        message: String?,
        agentId: String?,
        agentHostname: String?,
        agentTags: List<String> = emptyList(),
        triggerSource: TriggerSource,
        startedAt: Instant,
        startNanos: Long,
        chainDepth: Int,
        triggerEvent: ExecutionEvent?,
        logs: List<ScriptLogEntry> = emptyList(),
        steps: List<StepTrace> = emptyList()
    ): ExecutionRun {
        return ExecutionRun(
            runId = runId,
            taskId = taskId,
            runNumber = runNumber,
            message = message,
            agentId = agentId,
            agentHostname = agentHostname,
            agentTags = agentTags,
            triggerSource = triggerSource,
            status = ExecutionStatus.CANCELLED,
            startedAt = startedAt,
            finishedAt = Instant.now(),
            durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis(),
            logs = logs,
            steps = steps,
            errorCode = "EXECUTION_CANCELLED",
            errorMessage = "Execution was cancelled",
            chainDepth = chainDepth,
            triggerEvent = triggerEvent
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
            if (seen.add(tag.lowercase())) {
                result.add(tag)
                if (result.size >= MAX_AGENT_TAGS) {
                    break
                }
            }
        }
        return result
    }

    private fun buildExecutionBinding(
        context: ExecutionContext,
        workflowName: String,
        agentHostname: String?
    ): Map<String, Any?> {
        return mapOf(
            "runId" to context.runId,
            "taskId" to context.taskId,
            "workflowName" to workflowName,
            "runNumber" to context.runNumber,
            "message" to context.message,
            "agentId" to context.agentId,
            "agentHostname" to agentHostname,
            "agentTags" to context.agentTags,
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

    private fun parseStepDependencies(definition: TaskDefinition): Map<Int, List<String>> {
        val raw = definition.metadata["dslStepGraph"]?.takeIf { it.isNotBlank() } ?: return emptyMap()
        return runCatching {
            val specs = objectMapper.readValue(raw, Array<WorkflowStepSpecDto>::class.java)
            val map = HashMap<Int, List<String>>(specs.size)
            specs.forEachIndexed { idx, spec ->
                if (spec.dependsOn.isNotEmpty()) {
                    map[idx] = spec.dependsOn
                }
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun serializeStepOutput(value: Any?): String? {
        if (value == null) {
            return null
        }
        val text = when (value) {
            is String -> value
            else -> runCatching { objectMapper.writeValueAsString(value) }.getOrElse { value.toString() }
        }
        return if (text.length <= MAX_STEP_OUTPUT_CHARS) {
            text
        } else {
            text.take(MAX_STEP_OUTPUT_CHARS) + "...(truncated)"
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

    private fun notifyRunListeners(runId: String, event: WorkflowRunStreamEvent) {
        val listeners = runListeners[runId] ?: return
        for (listener in listeners) {
            runCatching { listener(event) }.onFailure { ex ->
                log.debug("Workflow run stream listener failed: runId={}", runId, ex)
            }
        }
    }

    private fun notifyRunListenersDone(runId: String, finalRun: ExecutionRun) {
        val listeners = runListeners.remove(runId) ?: return
        val doneEvent = WorkflowRunStreamEvent.Done(finalRun)
        for (listener in listeners) {
            runCatching { listener(doneEvent) }.onFailure { ex ->
                log.debug("Workflow run stream done listener failed: runId={}", runId, ex)
            }
        }
    }

    private fun removeRunListener(runId: String, listener: (WorkflowRunStreamEvent) -> Unit) {
        runListeners.computeIfPresent(runId) { _, list ->
            list.remove(listener)
            if (list.isEmpty()) null else list
        }
    }

    private class ActiveRunHandle(
        val runId: String,
        val taskId: String,
        initialRun: ExecutionRun,
        private val stepDepsByIndex: Map<Int, List<String>> = emptyMap()
    ) {
        val cancelled = AtomicBoolean(false)
        val logFlushPending = AtomicBoolean(false)

        @Volatile
        var future: Future<*>? = null

        @Volatile
        var workerThread: Thread? = null

        private val stepLock = ReentrantLock()
        private val stepTraces = LinkedHashMap<Int, StepTrace>()
        private val logChunks = ArrayList<StepLogChunk>()
        private var nextLogSeq: Long = 0L
        private var totalLogChars: Int = 0
        private var flushedLogSeq: Long = 0L

        @Volatile
        private var currentRun: ExecutionRun = initialRun
        val completion = CompletableFuture<ExecutionRun>()

        fun markRunning(agentId: String? = null, agentHostname: String? = null): ExecutionRun {
            return stepLock.withLock {
                currentRun = currentRun.copy(
                    agentId = agentId ?: currentRun.agentId,
                    agentHostname = agentHostname ?: currentRun.agentHostname,
                    status = ExecutionStatus.RUNNING,
                    steps = snapshotStepsLocked()
                )
                currentRun
            }
        }

        fun onStepBegin(index: Int, name: String, attempt: Int): ExecutionRun {
            return stepLock.withLock {
                val existing = stepTraces[index]
                val trace = if (existing != null) {
                    existing.copy(
                        name = name,
                        status = StepStatus.RUNNING,
                        finishedAt = null,
                        durationMs = null,
                        attempts = attempt,
                        errorMessage = null
                    )
                } else {
                    StepTrace(
                        index = index,
                        name = name,
                        status = StepStatus.RUNNING,
                        startedAt = Instant.now(),
                        attempts = attempt,
                        dependsOn = stepDepsByIndex[index].orEmpty()
                    )
                }
                stepTraces[index] = trace
                currentRun = currentRun.copy(steps = snapshotStepsLocked())
                currentRun
            }
        }

        fun onStepEnd(
            index: Int,
            name: String,
            status: StepStatus,
            attempts: Int,
            output: String?,
            errorMessage: String?
        ): ExecutionRun {
            return stepLock.withLock {
                val now = Instant.now()
                val existing = stepTraces[index]
                val startedAt = existing?.startedAt ?: now
                val durationMs = if (status == StepStatus.SKIPPED) {
                    0L
                } else {
                    Duration.between(startedAt, now).toMillis().coerceAtLeast(0L)
                }
                stepTraces[index] = StepTrace(
                    index = index,
                    name = name,
                    status = status,
                    startedAt = startedAt,
                    finishedAt = now,
                    durationMs = durationMs,
                    attempts = attempts,
                    output = output,
                    errorMessage = errorMessage,
                    dependsOn = existing?.dependsOn?.takeIf { it.isNotEmpty() } ?: stepDepsByIndex[index].orEmpty()
                )
                currentRun = currentRun.copy(steps = snapshotStepsLocked())
                currentRun
            }
        }

        fun appendLogChunk(
            stepIndex: Int?,
            stream: LogStreamType,
            text: String,
            timestamp: Instant
        ): StepLogChunk? {
            if (text.isEmpty()) {
                return null
            }
            return stepLock.withLock {
                if (logChunks.size >= MAX_RUN_LOG_CHUNKS || totalLogChars >= MAX_RUN_LOG_CHARS) {
                    return@withLock null
                }
                val remaining = MAX_RUN_LOG_CHARS - totalLogChars
                val clipped = if (text.length > remaining) text.take(remaining) else text
                if (clipped.isEmpty()) {
                    return@withLock null
                }
                nextLogSeq += 1L
                totalLogChars += clipped.length
                val chunk = StepLogChunk(
                    seq = nextLogSeq,
                    stepIndex = stepIndex,
                    stream = stream,
                    text = clipped,
                    timestamp = timestamp
                )
                logChunks.add(chunk)
                chunk
            }
        }

        fun snapshotLogs(afterSeq: Long = 0L, stepIndex: Int? = null): List<StepLogChunk> {
            return stepLock.withLock {
                logChunks.filter { chunk ->
                    chunk.seq > afterSeq && (stepIndex == null || chunk.stepIndex == stepIndex)
                }
            }
        }

        fun snapshotUnflushedLogs(): List<StepLogChunk> {
            return stepLock.withLock {
                if (logChunks.isEmpty() || nextLogSeq <= flushedLogSeq) {
                    emptyList()
                } else {
                    logChunks.filter { it.seq > flushedLogSeq }
                }
            }
        }

        fun markLogsFlushed(maxSeq: Long) {
            stepLock.withLock {
                if (maxSeq > flushedLogSeq) {
                    flushedLogSeq = maxSeq
                }
            }
        }

        fun snapshotAllLogs(): List<StepLogChunk> {
            return stepLock.withLock { logChunks.toList() }
        }

        fun snapshotWithLogs(): Pair<ExecutionRun, List<StepLogChunk>> {
            return stepLock.withLock { currentRun to logChunks.toList() }
        }

        fun finalizeSteps(finalStatus: ExecutionStatus, errorMessage: String?): List<StepTrace> {
            return stepLock.withLock {
                val now = Instant.now()
                val danglingStatus = if (finalStatus == ExecutionStatus.CANCELLED) {
                    StepStatus.CANCELLED
                } else {
                    StepStatus.FAILED
                }
                for ((idx, trace) in stepTraces.entries) {
                    if (trace.status == StepStatus.RUNNING) {
                        val durationMs = Duration.between(trace.startedAt, now).toMillis().coerceAtLeast(0L)
                        stepTraces[idx] = trace.copy(
                            status = danglingStatus,
                            finishedAt = now,
                            durationMs = durationMs,
                            errorMessage = trace.errorMessage ?: errorMessage
                        )
                    }
                }
                val snapshot = snapshotStepsLocked()
                currentRun = currentRun.copy(steps = snapshot)
                snapshot
            }
        }

        private fun snapshotStepsLocked(): List<StepTrace> =
            stepTraces.values.sortedBy { it.index }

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
        var nextRunNumber: Long = 0L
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

        fun toCountersSnapshotLocked(): RuntimeCountersSnapshot {
            return RuntimeCountersSnapshot(
                nextRunNumber = nextRunNumber,
                totalRuns = totalRuns,
                succeededRuns = succeededRuns,
                failedRuns = failedRuns,
                cancelledRuns = cancelledRuns,
                skippedRuns = skippedRuns,
                hasLastSucceededOutput = hasLastSucceededOutput,
                lastSucceededOutput = lastSucceededOutput,
                lastChangedOutput = lastChangedOutput,
                lastChangedAt = lastChangedAt
            )
        }

        fun toSnapshotLocked(activeRunSnapshots: List<ExecutionRun> = emptyList()): TaskSnapshot {
            val combined = ArrayList<ExecutionRun>(history.size + activeRunSnapshots.size)
            combined.addAll(history)
            combined.addAll(activeRunSnapshots)
            val recent = combined.takeLast(RECENT_RUNS_LIMIT).map { run ->
                RecentRunSummary(
                    runId = run.runId,
                    runNumber = run.runNumber,
                    status = run.status,
                    durationMs = run.durationMs,
                    startedAt = run.startedAt
                )
            }
            val latestRun = activeRunSnapshots.lastOrNull() ?: lastRun
            return TaskSnapshot(
                taskId = definition.id,
                enabled = definition.enabled,
                activeRuns = activeRunIds.size,
                totalRuns = totalRuns,
                succeededRuns = succeededRuns,
                failedRuns = failedRuns,
                cancelledRuns = cancelledRuns,
                skippedRuns = skippedRuns,
                lastRun = latestRun,
                recentRuns = recent,
                lastSucceededOutput = lastSucceededOutput,
                lastChangedOutput = lastChangedOutput,
                lastChangedAt = lastChangedAt
            )
        }
    }

    companion object {
        private const val DEFAULT_REMOTE_TIMEOUT_MS = 30_000L
        private const val MIN_REMOTE_TIMEOUT_MS = 100L
        private const val MAX_REMOTE_TIMEOUT_MS = 600_000L
        private const val MIN_REMOTE_INSTRUCTIONS = 1_000L
        private const val MAX_REMOTE_INSTRUCTIONS = 50_000_000L
        private const val MAX_STEP_OUTPUT_CHARS = 2_048
        private const val MAX_STEP_ERROR_CHARS = 1_024
        private const val MAX_RUN_MESSAGE_CHARS = 200
        private const val RECENT_RUNS_LIMIT = 30
        private const val MAX_RUN_LOG_CHUNKS = 4_000
        private const val MAX_RUN_LOG_CHARS = 1_048_576
        private const val MAX_AGENT_TAGS = 16
        private const val LOG_FLUSH_CHUNK_INTERVAL = 50L
    }
}
