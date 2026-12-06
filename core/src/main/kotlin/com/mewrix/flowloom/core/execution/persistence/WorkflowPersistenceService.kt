package com.mewrix.flowloom.core.execution.persistence

import com.mewrix.flowloom.core.database.DatabaseManager
import com.mewrix.flowloom.core.execution.ExecutionEvent
import com.mewrix.flowloom.core.execution.ExecutionRun
import com.mewrix.flowloom.core.execution.ExecutionStatus
import com.mewrix.flowloom.core.execution.LogStreamType
import com.mewrix.flowloom.core.execution.OverlapPolicy
import com.mewrix.flowloom.core.execution.StepLogChunk
import com.mewrix.flowloom.core.execution.StepStatus
import com.mewrix.flowloom.core.execution.StepTrace
import com.mewrix.flowloom.core.execution.TaskDefinition
import com.mewrix.flowloom.core.execution.TaskTrigger
import com.mewrix.flowloom.core.execution.TriggerSource
import com.mewrix.flowloom.core.script.ScriptLimits
import com.mewrix.flowloom.core.script.ScriptLogEntry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * 单工作流累计统计与输出变更快照（用于与 DB 同步）。
 */
data class RuntimeCountersSnapshot(
    val nextRunNumber: Long,
    val totalRuns: Long,
    val succeededRuns: Long,
    val failedRuns: Long,
    val cancelledRuns: Long,
    val skippedRuns: Long,
    val hasLastSucceededOutput: Boolean,
    val lastSucceededOutput: Any?,
    val lastChangedOutput: Any?,
    val lastChangedAt: Instant?
)

/**
 * 启动/延迟初始化阶段从数据库恢复的完整工作流状态。
 */
data class HydratedTaskRecord(
    val definition: TaskDefinition,
    val counters: RuntimeCountersSnapshot,
    val recentRuns: List<ExecutionRun>
)

/**
 * Core 工作流定义、执行记录与步骤流式日志持久化服务（兼容 SQLite 与 PostgreSQL）。
 *
 * 所有数据库访问均以 [DatabaseManager.isConfigured] 为前提：
 * 在引导完成前静默退化为无操作（no-op），避免干扰引导前启动流程。
 */
@Service
class WorkflowPersistenceService(
    private val databaseManager: DatabaseManager,
    private val workflowDefinitionMapper: WorkflowDefinitionMapper,
    private val workflowRunMapper: WorkflowRunMapper,
    private val workflowRunLogMapper: WorkflowRunLogMapper,
    private val objectMapper: ObjectMapper,
    transactionManagerProvider: ObjectProvider<PlatformTransactionManager>
) {
    private val log = LoggerFactory.getLogger(WorkflowPersistenceService::class.java)
    private val transactionTemplate: TransactionTemplate? by lazy {
        transactionManagerProvider.ifAvailable?.let { TransactionTemplate(it) }
    }

    /**
     * 判断数据库是否已完成配置并可用于工作流持久化读写。
     */
    fun isAvailable(): Boolean = databaseManager.isConfigured()

    /**
     * 启动/延迟初始化恢复：
     * 1. 将 Core 重启前未进入终态（PENDING / RUNNING）的运行对账标记为 FAILED，并累计 `failed_runs`；
     * 2. 加载全部已持久化工作流定义、累计运行统计与每任务近期执行记录（由旧到新）。
     */
    fun hydrate(historyCapacityPerTask: Int): List<HydratedTaskRecord> {
        if (!isAvailable()) {
            return emptyList()
        }
        val runLimit = historyCapacityPerTask.coerceAtLeast(1)
        return inTransaction {
            reconcileInterruptedRuns()
            val definitions = workflowDefinitionMapper.findAll()
            definitions.map { entity ->
                val definition = toTaskDefinition(entity)
                val counters = toCountersSnapshot(entity)
                val recentRuns = workflowRunMapper.findRecentByTaskId(entity.id, runLimit)
                    .asReversed()
                    .map { toExecutionRun(it) }
                HydratedTaskRecord(
                    definition = definition,
                    counters = counters,
                    recentRuns = recentRuns
                )
            }
        }
    }

    /**
     * 持久化新增或更新的工作流定义（覆盖定义字段，保留已存在的累计运行统计与输出快照）。
     */
    fun saveDefinition(definition: TaskDefinition) {
        if (!isAvailable()) {
            return
        }
        val now = Instant.now()
        val entity = toDefinitionEntity(definition, now)
        inTransaction {
            workflowDefinitionMapper.upsertDefinition(entity)
        }
    }

    /**
     * 更新工作流启用/禁用状态。
     */
    fun updateEnabled(taskId: String, enabled: Boolean) {
        if (!isAvailable()) {
            return
        }
        inTransaction {
            workflowDefinitionMapper.updateEnabled(taskId, enabled, Instant.now())
        }
    }

    /**
     * 删除工作流定义（通过外键级联删除其关联运行记录与终端日志分片）。
     */
    fun deleteDefinition(taskId: String) {
        if (!isAvailable()) {
            return
        }
        inTransaction {
            workflowDefinitionMapper.deleteById(taskId)
        }
    }

    /**
     * 派发新执行时写入 PENDING 运行记录并同步更新工作流累计计数（`next_run_number` / `total_runs`）。
     */
    fun saveRunDispatched(run: ExecutionRun, counters: RuntimeCountersSnapshot) {
        if (!isAvailable()) {
            return
        }
        val now = Instant.now()
        val runEntity = toRunEntity(run)
        val counterEntity = toCounterUpdateEntity(run.taskId, counters, now)
        inTransaction {
            workflowDefinitionMapper.updateCounters(counterEntity)
            workflowRunMapper.upsertRun(runEntity)
        }
    }

    /**
     * 更新运行中状态（例如已解析目标 Agent 并进入 RUNNING）。
     */
    fun saveRunState(run: ExecutionRun) {
        if (!isAvailable()) {
            return
        }
        val runEntity = toRunEntity(run)
        inTransaction {
            workflowRunMapper.upsertRun(runEntity)
        }
    }

    /**
     * 增量刷盘步骤级流式终端日志分片（幂等去重，不覆盖 `workflow_run` 主行）。
     */
    fun flushLogChunks(runId: String, chunks: List<StepLogChunk>) {
        if (!isAvailable() || chunks.isEmpty()) {
            return
        }
        val entities = chunks.map { chunk ->
            WorkflowRunLogEntity(
                runId = runId,
                seq = chunk.seq,
                stepIndex = chunk.stepIndex,
                stream = chunk.stream.name,
                text = chunk.text,
                timestamp = chunk.timestamp
            )
        }
        inTransaction {
            entities.chunked(LOG_BATCH_SIZE).forEach { batch ->
                workflowRunLogMapper.insertBatchIgnoreConflict(batch)
            }
        }
    }

    /**
     * 持久化单次运行终态记录及最新工作流统计（含 `outputChanged` 与输出快照）。
     */
    fun saveRunCompletedMetadata(run: ExecutionRun, counters: RuntimeCountersSnapshot) {
        if (!isAvailable()) {
            return
        }
        val now = Instant.now()
        val runEntity = toRunEntity(run)
        val counterEntity = toCounterUpdateEntity(run.taskId, counters, now)
        inTransaction {
            workflowRunMapper.upsertRun(runEntity)
            workflowDefinitionMapper.updateCounters(counterEntity)
        }
    }

    /**
     * 原子累加自动触发被并发策略跳过的次数。
     */
    fun incrementSkippedRuns(taskId: String) {
        if (!isAvailable()) {
            return
        }
        inTransaction {
            workflowDefinitionMapper.incrementSkippedRuns(taskId, Instant.now())
        }
    }

    /**
     * 按 `runId` 从数据库兜底查询运行记录（用于超出内存容量或历史查询）。
     */
    fun findRun(runId: String): ExecutionRun? {
        if (!isAvailable()) {
            return null
        }
        return workflowRunMapper.findByRunId(runId)?.let(::toExecutionRun)
    }

    /**
     * 按 `runId` 从数据库查询步骤级终端日志分片；若运行不存在返回 null。
     */
    fun findRunLogs(runId: String, afterSeq: Long, stepIndex: Int?): List<StepLogChunk>? {
        if (!isAvailable()) {
            return null
        }
        if (workflowRunMapper.findByRunId(runId) == null) {
            return null
        }
        return workflowRunLogMapper.findByRunId(runId, afterSeq, stepIndex)
            .map(::toStepLogChunk)
    }

    /**
     * 按 `taskId` 从数据库查询近期执行历史（由旧到新返回，最多 `limit` 条）。
     */
    fun findHistory(taskId: String, limit: Int): List<ExecutionRun> {
        if (!isAvailable() || limit <= 0) {
            return emptyList()
        }
        return workflowRunMapper.findRecentByTaskId(taskId, limit)
            .asReversed()
            .map(::toExecutionRun)
    }

    private fun reconcileInterruptedRuns() {
        val interrupted = workflowRunMapper.findByStatuses(
            listOf(ExecutionStatus.PENDING.name, ExecutionStatus.RUNNING.name)
        )
        if (interrupted.isEmpty()) {
            return
        }
        val now = Instant.now()
        val interruptMsg = "Run interrupted by Core restart"
        for (entity in interrupted) {
            val steps = parseSteps(entity.stepsJson).map { step ->
                if (step.status == StepStatus.RUNNING) {
                    val stepDuration = Duration.between(step.startedAt, now).toMillis().coerceAtLeast(0L)
                    step.copy(
                        status = StepStatus.FAILED,
                        finishedAt = now,
                        durationMs = stepDuration,
                        errorMessage = step.errorMessage ?: interruptMsg
                    )
                } else {
                    step
                }
            }
            val durationMs = entity.startedAt?.let {
                Duration.between(it, now).toMillis().coerceAtLeast(0L)
            } ?: 0L
            val updated = entity.copy(
                status = ExecutionStatus.FAILED.name,
                finishedAt = now,
                durationMs = durationMs,
                stepsJson = serializeJson(steps, "[]"),
                errorCode = "CORE_RESTART_INTERRUPTED",
                errorMessage = interruptMsg
            )
            workflowRunMapper.upsertRun(updated)
            workflowDefinitionMapper.incrementFailedRuns(entity.taskId, now)
        }
        log.info("Reconciled {} interrupted workflow run(s) as FAILED after Core startup", interrupted.size)
    }

    private fun toDefinitionEntity(definition: TaskDefinition, now: Instant): WorkflowDefinitionEntity {
        val (triggerType, triggerConfig) = serializeTrigger(definition.trigger)
        val limitsJson = definition.limits?.let { limits ->
            val map = LinkedHashMap<String, Any?>()
            limits.maxInstructions?.let { map["maxInstructions"] = it }
            limits.timeout?.toMillis()?.let { map["timeoutMs"] = it }
            serializeJson(map, "null")
        }
        return WorkflowDefinitionEntity(
            id = definition.id,
            name = definition.name,
            script = definition.script,
            agentId = definition.agentId,
            agentTagsJson = serializeJson(definition.agentTags, "[]"),
            triggerType = triggerType,
            triggerConfigJson = triggerConfig,
            overlapPolicy = definition.overlapPolicy.name,
            maxConcurrentRuns = definition.maxConcurrentRuns,
            enabled = definition.enabled,
            limitsJson = limitsJson,
            defaultBindingsJson = serializeJson(definition.defaultBindings, "{}"),
            metadataJson = serializeJson(definition.metadata, "{}"),
            createdAt = now,
            updatedAt = now
        )
    }

    private fun toCounterUpdateEntity(
        taskId: String,
        counters: RuntimeCountersSnapshot,
        now: Instant
    ): WorkflowDefinitionEntity {
        return WorkflowDefinitionEntity(
            id = taskId,
            nextRunNumber = counters.nextRunNumber,
            totalRuns = counters.totalRuns,
            succeededRuns = counters.succeededRuns,
            failedRuns = counters.failedRuns,
            cancelledRuns = counters.cancelledRuns,
            skippedRuns = counters.skippedRuns,
            hasLastSucceededOutput = counters.hasLastSucceededOutput,
            lastSucceededOutputJson = counters.lastSucceededOutput?.let { serializeNullableJson(it) },
            lastChangedOutputJson = counters.lastChangedOutput?.let { serializeNullableJson(it) },
            lastChangedAt = counters.lastChangedAt,
            updatedAt = now
        )
    }

    private fun toTaskDefinition(entity: WorkflowDefinitionEntity): TaskDefinition {
        return TaskDefinition(
            id = entity.id,
            name = entity.name,
            script = entity.script,
            agentId = entity.agentId,
            agentTags = parseStringList(entity.agentTagsJson),
            trigger = parseTrigger(entity.triggerType, entity.triggerConfigJson),
            overlapPolicy = enumOrDefault(entity.overlapPolicy, OverlapPolicy.SKIP),
            maxConcurrentRuns = entity.maxConcurrentRuns,
            enabled = entity.enabled,
            limits = parseLimits(entity.limitsJson),
            defaultBindings = parseAnyMap(entity.defaultBindingsJson),
            metadata = parseStringMap(entity.metadataJson)
        )
    }

    private fun toCountersSnapshot(entity: WorkflowDefinitionEntity): RuntimeCountersSnapshot {
        return RuntimeCountersSnapshot(
            nextRunNumber = entity.nextRunNumber,
            totalRuns = entity.totalRuns,
            succeededRuns = entity.succeededRuns,
            failedRuns = entity.failedRuns,
            cancelledRuns = entity.cancelledRuns,
            skippedRuns = entity.skippedRuns,
            hasLastSucceededOutput = entity.hasLastSucceededOutput,
            lastSucceededOutput = parseNullableAny(entity.lastSucceededOutputJson),
            lastChangedOutput = parseNullableAny(entity.lastChangedOutputJson),
            lastChangedAt = entity.lastChangedAt
        )
    }

    private fun toRunEntity(run: ExecutionRun): WorkflowRunEntity {
        return WorkflowRunEntity(
            runId = run.runId,
            taskId = run.taskId,
            runNumber = run.runNumber,
            message = run.message,
            agentId = run.agentId,
            agentHostname = run.agentHostname,
            agentTagsJson = serializeJson(run.agentTags, "[]"),
            triggerSource = run.triggerSource.name,
            status = run.status.name,
            startedAt = run.startedAt,
            finishedAt = run.finishedAt,
            durationMs = run.durationMs,
            instructionsExecuted = run.instructionsExecuted,
            outputJson = run.output?.let { serializeNullableJson(it) },
            outputChanged = run.outputChanged,
            logsJson = serializeJson(run.logs, "[]"),
            stepsJson = serializeJson(run.steps, "[]"),
            errorCode = run.errorCode,
            errorMessage = run.errorMessage,
            chainDepth = run.chainDepth,
            triggerEventJson = run.triggerEvent?.let { serializeNullableJson(it) }
        )
    }

    private fun toExecutionRun(entity: WorkflowRunEntity): ExecutionRun {
        return ExecutionRun(
            runId = entity.runId,
            taskId = entity.taskId,
            runNumber = entity.runNumber,
            message = entity.message,
            agentId = entity.agentId,
            agentHostname = entity.agentHostname,
            agentTags = parseStringList(entity.agentTagsJson),
            triggerSource = enumOrDefault(entity.triggerSource, TriggerSource.MANUAL),
            status = enumOrDefault(entity.status, ExecutionStatus.FAILED),
            startedAt = entity.startedAt ?: Instant.EPOCH,
            finishedAt = entity.finishedAt,
            durationMs = entity.durationMs,
            instructionsExecuted = entity.instructionsExecuted,
            output = parseNullableAny(entity.outputJson),
            outputChanged = entity.outputChanged,
            logs = parseLogs(entity.logsJson),
            steps = parseSteps(entity.stepsJson),
            errorCode = entity.errorCode,
            errorMessage = entity.errorMessage,
            chainDepth = entity.chainDepth,
            triggerEvent = parseTriggerEvent(entity.triggerEventJson)
        )
    }

    private fun toStepLogChunk(entity: WorkflowRunLogEntity): StepLogChunk {
        return StepLogChunk(
            seq = entity.seq,
            stepIndex = entity.stepIndex,
            stream = enumOrDefault(entity.stream, LogStreamType.STDOUT),
            text = entity.text,
            timestamp = entity.timestamp ?: Instant.EPOCH
        )
    }

    private fun serializeTrigger(trigger: TaskTrigger): Pair<String, String> {
        return when (trigger) {
            is TaskTrigger.Manual -> "MANUAL" to "{}"
            is TaskTrigger.Interval -> "INTERVAL" to serializeJson(
                mapOf(
                    "everyMs" to trigger.every.toMillis(),
                    "initialDelayMs" to trigger.initialDelay.toMillis()
                ),
                "{}"
            )

            is TaskTrigger.Cron -> "CRON" to serializeJson(
                mapOf(
                    "expression" to trigger.expression,
                    "zoneId" to trigger.zoneId
                ),
                "{}"
            )

            is TaskTrigger.Event -> "EVENT" to serializeJson(
                mapOf("eventType" to trigger.eventType),
                "{}"
            )
        }
    }

    private fun parseTrigger(type: String, configJson: String): TaskTrigger {
        val map = parseAnyMap(configJson)
        return when (type.uppercase()) {
            "INTERVAL" -> {
                val everyMs = (map["everyMs"] as? Number)?.toLong()?.coerceAtLeast(1L) ?: 60_000L
                val initialDelayMs = (map["initialDelayMs"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                TaskTrigger.Interval(
                    every = Duration.ofMillis(everyMs),
                    initialDelay = Duration.ofMillis(initialDelayMs)
                )
            }

            "CRON" -> {
                val expression = map["expression"]?.toString()?.takeIf { it.isNotBlank() } ?: "0 * * * * *"
                val zoneId = map["zoneId"]?.toString()?.takeIf { it.isNotBlank() } ?: ZoneId.systemDefault().id
                TaskTrigger.Cron(expression = expression, zoneId = zoneId)
            }

            "EVENT" -> {
                val eventType = map["eventType"]?.toString()?.takeIf { it.isNotBlank() } ?: "unknown"
                TaskTrigger.Event(eventType = eventType)
            }

            else -> TaskTrigger.Manual
        }
    }

    private fun parseLimits(json: String?): ScriptLimits? {
        if (json.isNullOrBlank()) {
            return null
        }
        return runCatching {
            val map = parseAnyMap(json)
            val maxInstructions = (map["maxInstructions"] as? Number)?.toLong()?.takeIf { it > 0L }
            val timeout = (map["timeoutMs"] as? Number)?.toLong()?.takeIf { it > 0L }?.let(Duration::ofMillis)
            if (maxInstructions == null && timeout == null) {
                null
            } else {
                ScriptLimits(maxInstructions = maxInstructions, timeout = timeout)
            }
        }.getOrNull()
    }

    private fun serializeJson(value: Any, fallback: String): String {
        return runCatching { objectMapper.writeValueAsString(value) }.getOrElse { ex ->
            log.warn("Failed to serialize workflow value to JSON: {}", ex.message)
            fallback
        }
    }

    private fun serializeNullableJson(value: Any): String? {
        return runCatching { objectMapper.writeValueAsString(value) }.getOrElse { ex ->
            log.warn("Failed to serialize nullable workflow value to JSON: {}", ex.message)
            null
        }
    }

    private fun parseNullableAny(json: String?): Any? {
        if (json.isNullOrBlank()) {
            return null
        }
        return runCatching { objectMapper.readValue(json, Any::class.java) }.getOrNull()
    }

    private fun parseStringList(json: String?): List<String> {
        if (json.isNullOrBlank()) {
            return emptyList()
        }
        return runCatching {
            objectMapper.readValue(json, Array<String>::class.java).toList()
        }.getOrDefault(emptyList())
    }

    private fun parseAnyMap(json: String?): Map<String, Any?> {
        if (json.isNullOrBlank()) {
            return emptyMap()
        }
        return runCatching {
            val raw = objectMapper.readValue(json, Map::class.java)
            val result = LinkedHashMap<String, Any?>(raw.size)
            for ((k, v) in raw) {
                if (k != null) {
                    result[k.toString()] = v
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun parseStringMap(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) {
            return emptyMap()
        }
        return runCatching {
            val raw = objectMapper.readValue(json, Map::class.java)
            val result = LinkedHashMap<String, String>(raw.size)
            for ((k, v) in raw) {
                if (k != null && v != null) {
                    result[k.toString()] = v.toString()
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun parseLogs(json: String?): List<ScriptLogEntry> {
        if (json.isNullOrBlank()) {
            return emptyList()
        }
        return runCatching {
            objectMapper.readValue(json, Array<ScriptLogEntry>::class.java).toList()
        }.getOrDefault(emptyList())
    }

    private fun parseSteps(json: String?): List<StepTrace> {
        if (json.isNullOrBlank()) {
            return emptyList()
        }
        return runCatching {
            objectMapper.readValue(json, Array<StepTrace>::class.java).toList()
        }.getOrDefault(emptyList())
    }

    private fun parseTriggerEvent(json: String?): ExecutionEvent? {
        if (json.isNullOrBlank()) {
            return null
        }
        return runCatching {
            objectMapper.readValue(json, ExecutionEvent::class.java)
        }.getOrNull()
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(raw: String?, default: E): E {
        if (raw.isNullOrBlank()) {
            return default
        }
        return E::class.java.enumConstants.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: default
    }

    private fun <T> inTransaction(block: () -> T): T {
        val template = transactionTemplate
        return if (template != null) {
            template.execute { block() }
        } else {
            block()
        }
    }

    companion object {
        private const val LOG_BATCH_SIZE = 100
    }
}
