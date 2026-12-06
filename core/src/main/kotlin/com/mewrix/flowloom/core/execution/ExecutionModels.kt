package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.script.ScriptLimits
import com.mewrix.flowloom.core.script.ScriptLogEntry
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CompletableFuture

/**
 * 任务触发器定义。
 */
sealed interface TaskTrigger {
    /** 仅手动或由上游任务显式触发。 */
    data object Manual : TaskTrigger

    /** 固定间隔触发（支持毫秒级高频状态轮询）。 */
    data class Interval(
        val every: Duration,
        val initialDelay: Duration = Duration.ZERO
    ) : TaskTrigger

    /** Cron 表达式定时触发。 */
    data class Cron(
        val expression: String,
        val zoneId: String = ZoneId.systemDefault().id
    ) : TaskTrigger

    /** 订阅指定事件类型触发。 */
    data class Event(
        val eventType: String
    ) : TaskTrigger
}

/**
 * 同一任务并发重叠策略。
 */
enum class OverlapPolicy {
    /** 当前任务仍在运行达到并发上限时跳过新触发。 */
    SKIP,

    /** 允许在单任务并发上限内并行运行多个实例。 */
    ALLOW_PARALLEL
}

/**
 * 单次执行的触发来源。
 */
enum class TriggerSource {
    MANUAL,
    SCHEDULE,
    EVENT,
    TASK_CALL
}

/**
 * 执行状态。
 */
enum class ExecutionStatus(val isTerminal: Boolean) {
    PENDING(false),
    RUNNING(false),
    SUCCEEDED(true),
    FAILED(true),
    TIMEOUT(true),
    CANCELLED(true)
}

/**
 * 工作流单个步骤的执行状态。
 */
enum class StepStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
    SKIPPED,
    CANCELLED
}

/**
 * 步骤级流式终端日志来源类型。
 */
enum class LogStreamType {
    STDOUT,
    STDERR,
    SYSTEM,
    CONSOLE
}

/**
 * 归属于工作流单次运行的流式终端日志分片（保留原始 ANSI 转义序列）。
 */
data class StepLogChunk(
    val seq: Long,
    val stepIndex: Int?,
    val stream: LogStreamType,
    val text: String,
    val timestamp: Instant
)

/**
 * 面向实时订阅者（如 SSE）推送的工作流运行事件。
 */
sealed interface WorkflowRunStreamEvent {
    data class Snapshot(
        val run: ExecutionRun,
        val logs: List<StepLogChunk>
    ) : WorkflowRunStreamEvent

    data class StepUpdate(
        val run: ExecutionRun
    ) : WorkflowRunStreamEvent

    data class LogChunk(
        val chunk: StepLogChunk
    ) : WorkflowRunStreamEvent

    data class Done(
        val run: ExecutionRun
    ) : WorkflowRunStreamEvent
}

/**
 * 工作流单步执行轨迹记录。
 *
 * @property index 步骤在流水线中的顺序索引（从 0 开始）
 * @property name 步骤名称
 * @property status 步骤状态
 * @property startedAt 步骤首次开始执行时间
 * @property finishedAt 步骤结束时间
 * @property durationMs 步骤总耗时（毫秒，含重试等待）
 * @property attempts 实际尝试次数（跳过为 0，正常为 1，发生重试时 > 1）
 * @property output 步骤输出摘要（JSON 文本，已做长度截断）
 * @property errorMessage 步骤失败时的错误描述
 * @property dependsOn 当前步骤在 DAG 中声明的显式上游依赖步骤名列表
 */
data class StepTrace(
    val index: Int,
    val name: String,
    val status: StepStatus,
    val startedAt: Instant,
    val finishedAt: Instant? = null,
    val durationMs: Long? = null,
    val attempts: Int = 1,
    val output: String? = null,
    val errorMessage: String? = null,
    val dependsOn: List<String> = emptyList()
)

/**
 * 注册到执行引擎中的任务定义。
 *
 * @property id 任务唯一标识
 * @property name 任务显示名称
 * @property script 可执行的 ES6 脚本源码
 * @property agentId 可选指定执行目标 Agent ID；为 null 时优先按 [agentTags] 队列路由，其次回退至默认执行设备
 * @property agentTags 可选目标 Agent 标签队列选择器（需同时满足全部标签，按最少负载优先派发）
 * @property trigger 触发器配置
 * @property overlapPolicy 重叠触发策略
 * @property maxConcurrentRuns 单任务并发上限（仅在 [OverlapPolicy.ALLOW_PARALLEL] 下生效）
 * @property enabled 是否启用自动触发与调度
 * @property limits 单次脚本执行的收紧沙箱配额
 * @property defaultBindings 默认注入脚本全局作用域的变量
 * @property metadata 扩展元数据
 */
data class TaskDefinition(
    val id: String,
    val name: String = id,
    val script: String,
    val agentId: String? = null,
    val agentTags: List<String> = emptyList(),
    val trigger: TaskTrigger = TaskTrigger.Manual,
    val overlapPolicy: OverlapPolicy = OverlapPolicy.SKIP,
    val maxConcurrentRuns: Int? = null,
    val enabled: Boolean = true,
    val limits: ScriptLimits? = null,
    val defaultBindings: Map<String, Any?> = emptyMap(),
    val metadata: Map<String, String> = emptyMap()
)

/**
 * 事件总线触发负载。
 */
data class ExecutionEvent(
    val eventType: String,
    val payload: Map<String, Any?> = emptyMap(),
    val emittedAt: Instant = Instant.now(),
    val sourceTaskId: String? = null,
    val sourceRunId: String? = null
)

/**
 * 单次任务执行记录。
 */
data class ExecutionRun(
    val runId: String,
    val taskId: String,
    val runNumber: Long = 0L,
    val message: String? = null,
    val agentId: String? = null,
    val agentHostname: String? = null,
    val agentTags: List<String> = emptyList(),
    val triggerSource: TriggerSource,
    val status: ExecutionStatus,
    val startedAt: Instant,
    val finishedAt: Instant? = null,
    val durationMs: Long? = null,
    val instructionsExecuted: Long? = null,
    val output: Any? = null,
    val outputChanged: Boolean = false,
    val logs: List<ScriptLogEntry> = emptyList(),
    val steps: List<StepTrace> = emptyList(),
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val chainDepth: Int = 0,
    val triggerEvent: ExecutionEvent? = null
)

/**
 * 目录页构建历史柱状条所需的轻量级单次运行摘要。
 */
data class RecentRunSummary(
    val runId: String,
    val runNumber: Long,
    val status: ExecutionStatus,
    val durationMs: Long? = null,
    val startedAt: Instant
)

/**
 * 异步派发任务后返回的运行句柄。
 */
data class ExecutionLaunch(
    val runId: String,
    val taskId: String,
    val runNumber: Long = 0L,
    val completion: CompletableFuture<ExecutionRun>
)

/**
 * 任务聚合运行快照（含高频轮询变更摘要与近期构建历史条）。
 */
data class TaskSnapshot(
    val taskId: String,
    val enabled: Boolean,
    val activeRuns: Int,
    val totalRuns: Long,
    val succeededRuns: Long,
    val failedRuns: Long,
    val cancelledRuns: Long,
    val skippedRuns: Long,
    val lastRun: ExecutionRun?,
    val recentRuns: List<RecentRunSummary> = emptyList(),
    val lastSucceededOutput: Any?,
    val lastChangedOutput: Any?,
    val lastChangedAt: Instant?
)

/**
 * 提供给 [ExecutionHostContributor] 的单次运行上下文。
 */
data class ExecutionContext(
    val runId: String,
    val taskId: String,
    val runNumber: Long = 0L,
    val message: String? = null,
    val agentId: String? = null,
    val agentTags: List<String> = emptyList(),
    val triggerSource: TriggerSource,
    val chainDepth: Int,
    val event: ExecutionEvent?,
    val isCancelled: () -> Boolean
)

/**
 * 执行引擎异常。
 */
class ExecutionException(
    val errorCode: ExecutionErrorCode,
    override val message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)
