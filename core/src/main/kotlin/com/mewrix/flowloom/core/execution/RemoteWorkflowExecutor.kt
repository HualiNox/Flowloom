package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.script.HostFunction
import com.mewrix.flowloom.core.script.ScriptLogEntry
import java.time.Instant

/**
 * 解析后的在线执行目标设备信息。
 */
data class ResolvedExecutionTarget(
    val agentId: String,
    val hostname: String? = null
)

/**
 * 下发至远端 Agent 执行的单次工作流请求载荷与回调句柄。
 */
data class RemoteWorkflowExecutionRequest(
    val runId: String,
    val taskId: String,
    val agentId: String,
    val script: String,
    val prelude: String,
    val sourceName: String,
    val timeoutMs: Long,
    val maxInstructions: Long,
    val execution: Map<String, Any?>,
    val params: Map<String, Any?>,
    val bindings: Map<String, Any?>,
    val env: Map<String, String> = emptyMap(),
    val enabledHosts: List<String>,
    val hostTargets: Map<String, Map<String, HostFunction>>,
    val onStepBegin: (index: Int, name: String, attempt: Int) -> Unit,
    val onStepEnd: (
        index: Int,
        name: String,
        status: StepStatus,
        attempts: Int,
        output: Any?,
        errorMessage: String?
    ) -> Unit,
    val onLogChunk: (
        stepIndex: Int?,
        stream: LogStreamType,
        text: String,
        timestamp: Instant
    ) -> Unit = { _, _, _, _ -> }
)

/**
 * 远端 Agent 返回的工作流执行结果。
 */
data class RemoteWorkflowExecutionResult(
    val status: ExecutionStatus,
    val output: Any? = null,
    val logs: List<ScriptLogEntry> = emptyList(),
    val durationMs: Long? = null,
    val instructionsExecuted: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null
)

/**
 * 远端工作流执行派发器接口。
 *
 * Flowloom Core 严格禁止在本地执行用户工作流脚本，所有工作流均必须通过该接口解析在线目标 Agent 并远端执行。
 */
interface RemoteWorkflowExecutor {

    /**
     * 解析并校验目标执行 Agent：
     * 1. 若显式提供 `requestedAgentId`，定向校验该设备存在且在线；
     * 2. 否则若提供非空 `requestedTags`，在所有在线加密 WS 设备中筛选满足全部标签的候选，并按最少活跃任务数优先选机；
     * 3. 否则回退至实例默认执行设备并校验在线。
     *
     * @throws ExecutionException 未配置默认设备、无匹配在线设备、设备不存在或设备离线时抛出，绝不回退 Core 本地执行
     */
    fun resolveTarget(
        requestedAgentId: String?,
        requestedTags: List<String> = emptyList()
    ): ResolvedExecutionTarget

    /**
     * 兼容方法：解析目标执行设备 ID。
     */
    fun resolveTargetAgentId(
        requestedAgentId: String?,
        requestedTags: List<String> = emptyList()
    ): String = resolveTarget(requestedAgentId, requestedTags).agentId

    /**
     * 将工作流脚本与上下文下发至目标 Agent 执行并等待结果返回。
     */
    fun execute(request: RemoteWorkflowExecutionRequest): RemoteWorkflowExecutionResult

    /**
     * 向正在执行指定 `runId` 的远端 Agent 下发取消指令并解除本地等待。
     */
    fun cancel(runId: String, reason: String = "cancelled")
}
