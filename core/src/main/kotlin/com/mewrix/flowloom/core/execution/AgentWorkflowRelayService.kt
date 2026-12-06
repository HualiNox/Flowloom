package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.AgentService
import com.mewrix.flowloom.core.agent.dto.response.AgentResponse
import com.mewrix.flowloom.core.agent.ws.AgentWsClientFrame
import com.mewrix.flowloom.core.agent.ws.AgentWsDisconnectedEvent
import com.mewrix.flowloom.core.agent.ws.AgentWsRegistry
import com.mewrix.flowloom.core.agent.ws.AgentWsServerFrame
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.script.HostFunction
import com.mewrix.flowloom.core.script.ScriptErrorCode
import com.mewrix.flowloom.core.script.ScriptLogEntry
import com.mewrix.flowloom.core.script.ScriptLogLevel
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * 基于 Agent 加密 WebSocket 主信道的远端工作流执行中继服务：
 * - 解析目标执行设备（显式 `agentId` -> 标签队列 `agentTags` 最少负载路由 -> 实例默认执行设备）并校验在线加密 WS 会话，绝不回退至 Core 本地执行；
 * - 下发 `workflow_execute` / `workflow_cancel` 控制帧，并接收 Agent 实时上报的 `workflow_step`、`workflow_log` 与最终 `workflow_result`；
 * - 在独立虚拟线程上处理 Agent 回调的 `workflow_host_call` 控制面 RPC（`emitEvent` / `triggerTask` 等），避免阻塞 WS 收帧线程；
 * - 监听 [AgentWsDisconnectedEvent]，在设备断连时立即终止该设备上所有运行中的工作流并标记为 [ExecutionErrorCode.AGENT_DISCONNECTED]。
 */
@Service
class AgentWorkflowRelayService(
    private val agentService: AgentService,
    private val agentWsRegistry: AgentWsRegistry,
    private val objectMapper: ObjectMapper
) : RemoteWorkflowExecutor, DisposableBean {

    private class ActiveRemoteRun(
        val runId: String,
        val agentId: String,
        val agentWsSessionId: String,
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
        ) -> Unit,
        val completion: CompletableFuture<RemoteWorkflowExecutionResult> = CompletableFuture()
    )

    private val log = LoggerFactory.getLogger(AgentWorkflowRelayService::class.java)
    private val activeRuns = ConcurrentHashMap<String, ActiveRemoteRun>()
    private val lastDispatchedSeq = ConcurrentHashMap<String, Long>()
    private val dispatchSequence = AtomicLong(0L)
    private val hostCallExecutor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

    override fun resolveTarget(
        requestedAgentId: String?,
        requestedTags: List<String>
    ): ResolvedExecutionTarget {
        val normalizedId = requestedAgentId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedTags = normalizeRequestedTags(requestedTags)

        if (normalizedId == null && normalizedTags.isNotEmpty()) {
            return resolveTargetByTags(normalizedTags)
        }

        val resolved = agentService.resolveExecutionAgent(normalizedId)
        if (resolved.errorCode != CommonErrorCode.OK || resolved.data == null) {
            when (resolved.errorCode) {
                AgentErrorCode.DEFAULT_AGENT_NOT_CONFIGURED -> throw ExecutionException(
                    ExecutionErrorCode.DEFAULT_AGENT_NOT_CONFIGURED,
                    "No execution device is specified and no default execution device is configured"
                )

                AgentErrorCode.INVALID_AGENT_ID,
                AgentErrorCode.AGENT_NOT_FOUND -> throw ExecutionException(
                    ExecutionErrorCode.AGENT_NOT_FOUND,
                    "Target execution device not found: ${normalizedId ?: "(default)"}"
                )

                else -> throw ExecutionException(
                    ExecutionErrorCode.AGENT_NOT_FOUND,
                    "Unable to resolve target execution device: ${normalizedId ?: "(default)"}"
                )
            }
        }

        val targetAgent = resolved.data
        val activeSession = agentWsRegistry.getActive(targetAgent.id)
        if (activeSession == null) {
            val label = targetAgent.hostname?.takeIf { it.isNotBlank() } ?: targetAgent.id
            throw ExecutionException(
                ExecutionErrorCode.AGENT_OFFLINE,
                "Target execution device '$label' (${targetAgent.id}) is offline or not connected over WebSocket"
            )
        }
        return ResolvedExecutionTarget(
            agentId = targetAgent.id,
            hostname = targetAgent.hostname?.takeIf { it.isNotBlank() }
        )
    }

    /**
     * 按标签队列筛选所有具备活跃加密 WS 连接的在线 Agent，并按「当前活跃任务数最少 → 最近最少派发（轮询）」策略选机。
     */
    private fun resolveTargetByTags(requiredTags: List<String>): ResolvedExecutionTarget {
        val requiredLower = requiredTags.map { it.lowercase() }
        val candidates = agentService.listAgents().agents.filter { agent ->
            if (agentWsRegistry.getActive(agent.id) == null) {
                return@filter false
            }
            val effectiveTags = extractAgentEffectiveTags(agent)
            requiredLower.all { req -> effectiveTags.contains(req) }
        }

        if (candidates.isEmpty()) {
            throw ExecutionException(
                ExecutionErrorCode.NO_MATCHING_AGENT,
                "No online execution device matches required tags: [${requiredTags.joinToString(", ")}]"
            )
        }

        val activeCountByAgent = HashMap<String, Int>()
        for (run in activeRuns.values) {
            activeCountByAgent[run.agentId] = (activeCountByAgent[run.agentId] ?: 0) + 1
        }

        val selected = candidates.minWith(
            compareBy<AgentResponse>(
                { activeCountByAgent[it.id] ?: 0 },
                { lastDispatchedSeq[it.id] ?: 0L },
                { it.id }
            )
        )
        lastDispatchedSeq[selected.id] = dispatchSequence.incrementAndGet()

        log.debug(
            "Routed workflow by tags {} -> agent {} (hostname={}, activeRuns={}, candidates={})",
            requiredTags,
            selected.id,
            selected.hostname,
            activeCountByAgent[selected.id] ?: 0,
            candidates.size
        )

        return ResolvedExecutionTarget(
            agentId = selected.id,
            hostname = selected.hostname?.takeIf { it.isNotBlank() }
        )
    }

    private fun extractAgentEffectiveTags(agent: AgentResponse): Set<String> {
        val tags = LinkedHashSet<String>()
        agent.tag?.takeIf { it.isNotBlank() }?.let { raw ->
            raw.split(TAG_SPLIT_REGEX)
                .asSequence()
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .forEach { tags.add(it) }
        }
        agent.os?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { os ->
            tags.add(os)
            tags.add("os=$os")
        }
        agent.arch?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { arch ->
            tags.add(arch)
            tags.add("arch=$arch")
        }
        return tags
    }

    private fun normalizeRequestedTags(rawTags: List<String>): List<String> {
        if (rawTags.isEmpty()) {
            return emptyList()
        }
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()
        for (raw in rawTags) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                continue
            }
            val key = trimmed.lowercase()
            if (seen.add(key)) {
                result.add(trimmed)
                if (result.size >= MAX_AGENT_TAGS) {
                    break
                }
            }
        }
        return result
    }

    override fun execute(request: RemoteWorkflowExecutionRequest): RemoteWorkflowExecutionResult {
        val activeSession = agentWsRegistry.getActive(request.agentId)
            ?: throw ExecutionException(
                ExecutionErrorCode.AGENT_OFFLINE,
                "Target execution device '${request.agentId}' is offline or not connected over WebSocket"
            )

        val remoteRun = ActiveRemoteRun(
            runId = request.runId,
            agentId = request.agentId,
            agentWsSessionId = activeSession.session.id,
            hostTargets = request.hostTargets,
            onStepBegin = request.onStepBegin,
            onStepEnd = request.onStepEnd,
            onLogChunk = request.onLogChunk
        )
        activeRuns[request.runId] = remoteRun

        val executeFrame = AgentWsServerFrame(
            type = "workflow_execute",
            id = request.runId,
            runId = request.runId,
            taskId = request.taskId,
            script = request.script,
            prelude = request.prelude,
            sourceName = request.sourceName,
            timeoutMs = request.timeoutMs,
            maxInstructions = request.maxInstructions,
            execution = request.execution,
            params = request.params,
            bindings = request.bindings,
            env = request.env,
            enabledHosts = request.enabledHosts
        )

        val sent = try {
            activeSession.sendEncrypted(objectMapper.writeValueAsBytes(executeFrame))
        } catch (ex: Exception) {
            activeRuns.remove(request.runId, remoteRun)
            throw ExecutionException(
                ExecutionErrorCode.AGENT_EXECUTION_DISPATCH_FAILED,
                "Failed to serialize or send workflow dispatch frame to device '${request.agentId}': ${ex.message}",
                ex
            )
        }

        if (!sent) {
            activeRuns.remove(request.runId, remoteRun)
            throw ExecutionException(
                ExecutionErrorCode.AGENT_EXECUTION_DISPATCH_FAILED,
                "Failed to dispatch workflow execution to device '${request.agentId}'"
            )
        }

        log.debug(
            "Dispatched workflow execution to agent: taskId={}, runId={}, agentId={}, timeoutMs={}",
            request.taskId,
            request.runId,
            request.agentId,
            request.timeoutMs
        )

        return try {
            val waitMs = request.timeoutMs + WATCHDOG_GRACE_MS
            remoteRun.completion.get(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            sendCancelToAgent(remoteRun, "timeout")
            RemoteWorkflowExecutionResult(
                status = ExecutionStatus.TIMEOUT,
                errorCode = ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT.getCode(),
                errorMessage = "Workflow execution timed out on device '${request.agentId}' after ${request.timeoutMs} ms"
            )
        } catch (_: InterruptedException) {
            sendCancelToAgent(remoteRun, "cancelled")
            Thread.currentThread().interrupt()
            RemoteWorkflowExecutionResult(
                status = ExecutionStatus.CANCELLED,
                errorCode = "EXECUTION_CANCELLED",
                errorMessage = "Execution was cancelled"
            )
        } finally {
            activeRuns.remove(request.runId, remoteRun)
        }
    }

    override fun cancel(runId: String, reason: String) {
        val remoteRun = activeRuns[runId] ?: return
        sendCancelToAgent(remoteRun, reason)
        remoteRun.completion.complete(
            RemoteWorkflowExecutionResult(
                status = ExecutionStatus.CANCELLED,
                errorCode = "EXECUTION_CANCELLED",
                errorMessage = "Execution was cancelled"
            )
        )
    }

    /**
     * 处理 Agent 上报的工作流步骤开始/结束事件帧（`workflow_step`）。
     */
    fun handleWorkflowStep(agentId: String, agentWsSessionId: String, frame: AgentWsClientFrame) {
        val runId = frame.runId?.takeIf { it.isNotBlank() } ?: return
        val remoteRun = activeRuns[runId] ?: return
        if (remoteRun.agentId != agentId || remoteRun.agentWsSessionId != agentWsSessionId) {
            return
        }

        val index = frame.stepIndex ?: return
        val name = frame.stepName?.takeIf { it.isNotBlank() } ?: "step-$index"
        val attempts = (frame.attempts ?: 1).coerceAtLeast(0)

        when (frame.stepPhase?.lowercase()) {
            "begin" -> {
                runCatching {
                    remoteRun.onStepBegin(index, name, attempts.coerceAtLeast(1))
                }.onFailure { ex ->
                    log.debug("Failed to process workflow step begin callback: runId={}", runId, ex)
                }
            }

            "end" -> {
                val status = frame.stepStatus?.uppercase()?.let { raw ->
                    runCatching { StepStatus.valueOf(raw) }.getOrNull()
                } ?: StepStatus.SUCCEEDED
                runCatching {
                    remoteRun.onStepEnd(index, name, status, attempts, frame.output, frame.errorMessage)
                }.onFailure { ex ->
                    log.debug("Failed to process workflow step end callback: runId={}", runId, ex)
                }
            }
        }
    }

    /**
     * 处理 Agent 上报的工作流步骤级实时流式终端日志帧（`workflow_log`）。
     */
    fun handleWorkflowLog(agentId: String, agentWsSessionId: String, frame: AgentWsClientFrame) {
        val runId = frame.runId?.takeIf { it.isNotBlank() } ?: return
        val remoteRun = activeRuns[runId] ?: return
        if (remoteRun.agentId != agentId || remoteRun.agentWsSessionId != agentWsSessionId) {
            return
        }

        val text = frame.text?.takeIf { it.isNotEmpty() } ?: return
        val stream = frame.stream?.uppercase()?.let { raw ->
            runCatching { LogStreamType.valueOf(raw) }.getOrNull()
        } ?: LogStreamType.STDOUT
        val timestamp = frame.timestamp?.let { ts ->
            runCatching { Instant.parse(ts) }.getOrNull()
        } ?: Instant.now()

        runCatching {
            remoteRun.onLogChunk(frame.stepIndex, stream, text, timestamp)
        }.onFailure { ex ->
            log.debug("Failed to process workflow log chunk callback: runId={}", runId, ex)
        }
    }

    /**
     * 处理 Agent 在脚本运行期间发起的控制面宿主 RPC 调用（`workflow_host_call`）。
     * 在独立虚拟线程执行，确保绝不阻塞 WebSocket 帧接收循环。
     */
    fun handleWorkflowHostCall(agentId: String, agentWsSessionId: String, frame: AgentWsClientFrame) {
        val callId = frame.id?.takeIf { it.isNotBlank() } ?: return
        val runId = frame.runId?.takeIf { it.isNotBlank() } ?: return
        val target = frame.target?.trim()?.takeIf { it.isNotEmpty() }
        val method = frame.method?.trim()?.takeIf { it.isNotEmpty() }

        hostCallExecutor.execute {
            val activeSession = agentWsRegistry.getActive(agentId)
            if (activeSession == null || activeSession.session.id != agentWsSessionId) {
                return@execute
            }

            val remoteRun = activeRuns[runId]
            if (remoteRun == null || remoteRun.agentId != agentId || remoteRun.agentWsSessionId != agentWsSessionId) {
                sendHostCallResult(
                    activeSession = activeSession,
                    callId = callId,
                    runId = runId,
                    ok = false,
                    code = ExecutionErrorCode.RUN_NOT_FOUND.getCode(),
                    message = "Workflow run '$runId' is no longer active"
                )
                return@execute
            }

            if (target == null || method == null) {
                sendHostCallResult(
                    activeSession = activeSession,
                    callId = callId,
                    runId = runId,
                    ok = false,
                    code = CommonErrorCode.BAD_REQUEST.getCode(),
                    message = "Host RPC call requires both target and method"
                )
                return@execute
            }

            val hostFn = remoteRun.hostTargets[target]?.get(method)
            if (hostFn == null) {
                sendHostCallResult(
                    activeSession = activeSession,
                    callId = callId,
                    runId = runId,
                    ok = false,
                    code = CommonErrorCode.BAD_REQUEST.getCode(),
                    message = "Host capability '$target.$method' is not available"
                )
                return@execute
            }

            try {
                val result = hostFn.call(frame.args ?: emptyList())
                sendHostCallResult(
                    activeSession = activeSession,
                    callId = callId,
                    runId = runId,
                    ok = true,
                    data = result
                )
            } catch (ex: ExecutionException) {
                sendHostCallResult(
                    activeSession = activeSession,
                    callId = callId,
                    runId = runId,
                    ok = false,
                    code = ex.errorCode.getCode(),
                    message = ex.message
                )
            } catch (ex: Exception) {
                sendHostCallResult(
                    activeSession = activeSession,
                    callId = callId,
                    runId = runId,
                    ok = false,
                    code = "HOST_CALL_ERROR",
                    message = ex.message ?: "Host call '$target.$method' failed"
                )
            }
        }
    }

    /**
     * 处理 Agent 上报的工作流最终执行结果帧（`workflow_result`）。
     */
    fun handleWorkflowResult(agentId: String, agentWsSessionId: String, frame: AgentWsClientFrame) {
        val runId = frame.runId?.takeIf { it.isNotBlank() } ?: return
        val remoteRun = activeRuns[runId] ?: return
        if (remoteRun.agentId != agentId || remoteRun.agentWsSessionId != agentWsSessionId) {
            return
        }

        val status = frame.status?.uppercase()?.let { raw ->
            runCatching { ExecutionStatus.valueOf(raw) }.getOrNull()
        }?.takeIf { it.isTerminal } ?: ExecutionStatus.FAILED

        val logs = parseLogs(frame.logs)
        val result = RemoteWorkflowExecutionResult(
            status = status,
            output = frame.output,
            logs = logs,
            durationMs = frame.durationMs,
            instructionsExecuted = frame.instructionsExecuted,
            errorCode = frame.errorCode,
            errorMessage = frame.errorMessage ?: frame.message
        )
        remoteRun.completion.complete(result)
    }

    @EventListener
    fun onAgentWsDisconnected(event: AgentWsDisconnectedEvent) {
        val affected = activeRuns.values.filter {
            it.agentId == event.agentId && it.agentWsSessionId == event.agentWsSessionId
        }
        for (remoteRun in affected) {
            log.warn(
                "Aborting remote workflow run due to agent disconnect: runId={}, agentId={}, reason={}",
                remoteRun.runId,
                event.agentId,
                event.reason
            )
            remoteRun.completion.complete(
                RemoteWorkflowExecutionResult(
                    status = ExecutionStatus.FAILED,
                    errorCode = ExecutionErrorCode.AGENT_DISCONNECTED.getCode(),
                    errorMessage = "Execution device '${event.agentId}' disconnected during workflow run (${event.reason})"
                )
            )
        }
    }

    override fun destroy() {
        for (remoteRun in activeRuns.values) {
            remoteRun.completion.complete(
                RemoteWorkflowExecutionResult(
                    status = ExecutionStatus.CANCELLED,
                    errorCode = "EXECUTION_CANCELLED",
                    errorMessage = "Core is shutting down"
                )
            )
        }
        activeRuns.clear()
        hostCallExecutor.shutdownNow()
    }

    private fun sendCancelToAgent(remoteRun: ActiveRemoteRun, reason: String) {
        val activeSession = agentWsRegistry.getActive(remoteRun.agentId) ?: return
        if (activeSession.session.id != remoteRun.agentWsSessionId) {
            return
        }
        val cancelFrame = AgentWsServerFrame(
            type = "workflow_cancel",
            id = remoteRun.runId,
            runId = remoteRun.runId,
            reason = reason
        )
        runCatching {
            activeSession.sendEncrypted(objectMapper.writeValueAsBytes(cancelFrame))
        }
    }

    private fun sendHostCallResult(
        activeSession: AgentWsRegistry.ActiveAgentSession,
        callId: String,
        runId: String,
        ok: Boolean,
        data: Any? = null,
        code: String? = null,
        message: String? = null
    ) {
        val frame = AgentWsServerFrame(
            type = "workflow_host_result",
            id = callId,
            runId = runId,
            ok = ok,
            data = data,
            code = code,
            message = message
        )
        runCatching {
            activeSession.sendEncrypted(objectMapper.writeValueAsBytes(frame))
        }.onFailure { ex ->
            log.debug("Failed to send workflow host result frame: runId={}, callId={}", runId, callId, ex)
        }
    }

    private fun parseLogs(rawLogs: List<Map<String, Any?>>?): List<ScriptLogEntry> {
        if (rawLogs.isNullOrEmpty()) {
            return emptyList()
        }
        return rawLogs.take(MAX_LOG_ENTRIES).map { item ->
            val level = item["level"]?.toString()?.uppercase()?.let { raw ->
                runCatching { ScriptLogLevel.valueOf(raw) }.getOrNull()
            } ?: ScriptLogLevel.INFO
            val message = item["message"]?.toString().orEmpty().take(MAX_LOG_LINE_CHARS)
            val timestamp = item["timestamp"]?.toString()?.let { ts ->
                runCatching { Instant.parse(ts) }.getOrNull()
            } ?: Instant.now()
            ScriptLogEntry(level = level, message = message, timestamp = timestamp)
        }
    }

    companion object {
        private const val WATCHDOG_GRACE_MS = 10_000L
        private const val MAX_LOG_ENTRIES = 200
        private const val MAX_LOG_LINE_CHARS = 1_024
        private const val MAX_AGENT_TAGS = 16
        private val TAG_SPLIT_REGEX = Regex("[,;\\s]+")
    }
}
