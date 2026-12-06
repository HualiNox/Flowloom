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
     * 解析并校验目标执行 Agent（优先使用显式 `requestedAgentId`，否则回退至默认执行设备），
     * 并确认目标设备当前具备活跃加密 WebSocket 连接。
     *
     * @throws ExecutionException 未配置默认设备、设备不存在或设备离线时抛出，绝不回退 Core 本地执行
     */
    fun resolveTarget(requestedAgentId: String?): ResolvedExecutionTarget

    /**
     * 兼容方法：解析目标执行设备 ID。
     */
    fun resolveTargetAgentId(requestedAgentId: String?): String = resolveTarget(requestedAgentId).agentId

    /**
     * 将工作流脚本与上下文下发至目标 Agent 执行并等待结果返回。
     */
    fun execute(request: RemoteWorkflowExecutionRequest): RemoteWorkflowExecutionResult

    /**
     * 向正在执行指定 `runId` 的远端 Agent 下发取消指令并解除本地等待。
     */
    fun cancel(runId: String, reason: String = "cancelled")
}
