package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.execution.dto.WorkflowDslMetadataDto
import com.mewrix.flowloom.core.execution.dto.WorkflowStepSpecDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerType
import com.mewrix.flowloom.core.execution.properties.ExecutionProperties
import com.mewrix.flowloom.core.script.HostFunction
import com.mewrix.flowloom.core.script.ScriptLimits
import com.mewrix.flowloom.core.script.ScriptPrelude
import com.mewrix.flowloom.core.script.ScriptSandboxEngine
import com.mewrix.flowloom.core.script.ScriptSandboxException
import org.springframework.core.io.ClassPathResource
import org.springframework.scheduling.support.CronExpression
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

/**
 * 工作流 DSL 静态解析与校验结果。
 */
data class WorkflowDslInspectionResult(
    val valid: Boolean,
    val errorMessage: String? = null,
    val line: Int? = null,
    val column: Int? = null,
    val hasDsl: Boolean = false,
    val dsl: WorkflowDslMetadataDto? = null
)

/**
 * Flowloom TypeScript/ES6 工作流定义语法（DSL）运行时解析器与校验服务：
 * - 通过受控 ES6 前导脚本向沙箱作用域注入 `defineWorkflow`、`trigger`、`step` 构造原语；
 * - 支持在不执行业务步骤副作用的 `inspect` 模式下提取触发器、执行设备/标签队列、策略、超时、步骤清单与 DAG 依赖图；
 * - 在远端 Agent 的 `execute` 模式下复用同一份前导脚本构建统一 `ctx` 并顺序或并行 DAG 编排执行工作流步骤，同时保持用户源码行号零偏移。
 */
@Service
class WorkflowDslRuntime(
    private val scriptSandboxEngine: ScriptSandboxEngine,
    private val executionProperties: ExecutionProperties
) {

    /**
     * 校验脚本文本并在检测到 `defineWorkflow(...)` 时提取结构化工作流元数据（只读，绝不执行业务步骤）。
     */
    fun inspect(script: String, sourceName: String = "workflow.js"): WorkflowDslInspectionResult {
        val syntax = scriptSandboxEngine.validate(script, sourceName)
        if (!syntax.valid) {
            return WorkflowDslInspectionResult(
                valid = false,
                errorMessage = syntax.errorMessage,
                line = syntax.line,
                column = syntax.column
            )
        }

        val capturedRef = AtomicReference<Map<String, Any?>?>(null)
        val inspectBindings = mapOf<String, Any?>(
            BINDING_DSL_MODE to MODE_INSPECT,
            BINDING_PARAMS to emptyMap<String, Any?>(),
            "execution" to mapOf(
                "runId" to "inspect",
                "taskId" to "inspect",
                "runNumber" to 0L,
                "message" to null,
                "agentId" to null,
                "agentTags" to emptyList<String>(),
                "triggerSource" to TriggerSource.MANUAL.name,
                "chainDepth" to 0,
                "event" to null
            )
        )
        val inspectFunctions = mapOf(
            FUNCTION_CAPTURE_SPEC to HostFunction { args ->
                @Suppress("UNCHECKED_CAST")
                val raw = args.firstOrNull() as? Map<String, Any?>
                    ?: throw IllegalArgumentException("Invalid workflow DSL spec")
                capturedRef.set(raw)
                null
            },
            "emitEvent" to HostFunction { _ -> 0 },
            "triggerTask" to HostFunction { _ -> null }
        )

        try {
            scriptSandboxEngine.execute(
                source = script,
                bindings = inspectBindings,
                hostFunctions = inspectFunctions,
                limits = INSPECT_LIMITS,
                sourceName = sourceName,
                preludes = listOf(DSL_PRELUDE)
            )
        } catch (ex: ScriptSandboxException) {
            return WorkflowDslInspectionResult(
                valid = false,
                errorMessage = ex.message,
                line = ex.line,
                column = ex.column
            )
        }

        val captured = capturedRef.get() ?: return WorkflowDslInspectionResult(
            valid = true,
            hasDsl = false,
            dsl = null
        )

        return try {
            val dsl = mapCapturedSpec(captured)
            WorkflowDslInspectionResult(
                valid = true,
                hasDsl = true,
                dsl = dsl
            )
        } catch (ex: IllegalArgumentException) {
            WorkflowDslInspectionResult(
                valid = false,
                errorMessage = ex.message ?: "Invalid workflow definition"
            )
        }
    }

    private fun mapCapturedSpec(raw: Map<String, Any?>): WorkflowDslMetadataDto {
        val id = (raw["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val name = (raw["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val agentId = (raw["agentId"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val agentTags = parseAgentTags(raw["agentTags"])

        val rawTrigger = raw["trigger"] as? Map<*, *>
        val triggerDto = rawTrigger?.let { parseTriggerDto(it) }

        val overlapPolicy = (raw["overlapPolicy"] as? String)?.let { policy ->
            try {
                OverlapPolicy.valueOf(policy)
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Unsupported overlap policy: $policy")
            }
        }

        val maxConcurrentRuns = (raw["maxConcurrentRuns"] as? Number)?.toInt()?.also { count ->
            require(count > 0) { "maxConcurrentRuns must be positive" }
        }

        val enabled = raw["enabled"] as? Boolean

        val timeoutMs = (raw["timeoutMs"] as? Number)?.toLong()?.also { ms ->
            require(ms > 0) { "timeoutMs must be positive" }
        }

        val maxInstructions = (raw["maxInstructions"] as? Number)?.toLong()?.also { ins ->
            require(ins > 0) { "maxInstructions must be positive" }
        }

        val defaultBindings = LinkedHashMap<String, Any?>()
        val rawBindings = raw["defaultBindings"] as? Map<*, *>
        if (rawBindings != null) {
            for ((k, v) in rawBindings) {
                if (k != null) {
                    defaultBindings[k.toString()] = v
                }
            }
        }

        val steps = (raw["steps"] as? List<*>)
            ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
            ?: emptyList()

        val stepGraph = parseStepGraph(raw["stepGraph"], steps)
        val dagMode = (raw["dagMode"] as? Boolean) ?: stepGraph.any { it.dependsOn.isNotEmpty() }

        return WorkflowDslMetadataDto(
            id = id,
            name = name,
            agentId = agentId,
            agentTags = agentTags,
            trigger = triggerDto,
            overlapPolicy = overlapPolicy,
            maxConcurrentRuns = maxConcurrentRuns,
            enabled = enabled,
            timeoutMs = timeoutMs,
            maxInstructions = maxInstructions,
            defaultBindings = defaultBindings,
            steps = steps,
            stepGraph = stepGraph,
            dagMode = dagMode
        )
    }

    private fun parseStepGraph(rawGraph: Any?, fallbackSteps: List<String>): List<WorkflowStepSpecDto> {
        val list = rawGraph as? List<*>
        if (list.isNullOrEmpty()) {
            return fallbackSteps.map { WorkflowStepSpecDto(name = it) }
        }
        val result = ArrayList<WorkflowStepSpecDto>(list.size)
        for (item in list) {
            val map = item as? Map<*, *> ?: continue
            val name = map["name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val rawDeps = map["dependsOn"] as? List<*>
            val deps = rawDeps
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                ?.distinct()
                ?: emptyList()
            result.add(WorkflowStepSpecDto(name = name, dependsOn = deps))
        }
        return if (result.isNotEmpty()) result else fallbackSteps.map { WorkflowStepSpecDto(name = it) }
    }

    private fun parseAgentTags(raw: Any?): List<String> {
        if (raw == null) {
            return emptyList()
        }
        val list = raw as? List<*>
            ?: throw IllegalArgumentException("agentTags must be an array of non-empty strings")
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>(list.size)
        for (item in list) {
            val tag = (item as? String)?.trim()
                ?: throw IllegalArgumentException("Each item in agentTags must be a string")
            require(tag.isNotEmpty()) { "Each item in agentTags must be a non-empty string" }
            require(tag.length <= MAX_AGENT_TAG_LENGTH) {
                "Agent tag exceeds maximum length ($MAX_AGENT_TAG_LENGTH): $tag"
            }
            if (seen.add(tag.lowercase())) {
                result.add(tag)
            }
        }
        require(result.size <= MAX_AGENT_TAGS) {
            "agentTags cannot exceed $MAX_AGENT_TAGS tags"
        }
        return result
    }

    private fun parseTriggerDto(rawTrigger: Map<*, *>): WorkflowTriggerDto {
        val rawType = rawTrigger["type"]?.toString()?.trim()?.uppercase()
            ?: throw IllegalArgumentException("trigger.type is required")
        val triggerType = try {
            WorkflowTriggerType.valueOf(rawType)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Unsupported trigger type: $rawType")
        }

        return when (triggerType) {
            WorkflowTriggerType.MANUAL -> WorkflowTriggerDto(type = WorkflowTriggerType.MANUAL)
            WorkflowTriggerType.INTERVAL -> {
                val everyMs = (rawTrigger["everyMs"] as? Number)?.toLong()
                    ?: throw IllegalArgumentException("trigger.everyMs is required for INTERVAL trigger")
                require(everyMs >= executionProperties.minIntervalMs) {
                    "Interval trigger period must be at least ${executionProperties.minIntervalMs} ms"
                }
                val initialDelayMs = (rawTrigger["initialDelayMs"] as? Number)?.toLong() ?: 0L
                require(initialDelayMs >= 0) {
                    "Interval trigger initialDelayMs must not be negative"
                }
                WorkflowTriggerDto(
                    type = WorkflowTriggerType.INTERVAL,
                    everyMs = everyMs,
                    initialDelayMs = initialDelayMs
                )
            }

            WorkflowTriggerType.CRON -> {
                val expr = rawTrigger["cronExpression"]?.toString()?.trim().orEmpty()
                require(expr.isNotEmpty()) { "cronExpression is required for CRON trigger" }
                require(CronExpression.isValidExpression(expr)) { "Invalid cron expression: $expr" }
                val zoneId = rawTrigger["zoneId"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: ZoneId.systemDefault().id
                try {
                    ZoneId.of(zoneId)
                } catch (_: Exception) {
                    throw IllegalArgumentException("Invalid time zone id: $zoneId")
                }
                WorkflowTriggerDto(
                    type = WorkflowTriggerType.CRON,
                    cronExpression = expr,
                    zoneId = zoneId
                )
            }

            WorkflowTriggerType.EVENT -> {
                val eventType = rawTrigger["eventType"]?.toString()?.trim().orEmpty()
                require(eventType.isNotEmpty()) { "eventType is required for EVENT trigger" }
                WorkflowTriggerDto(
                    type = WorkflowTriggerType.EVENT,
                    eventType = eventType
                )
            }
        }
    }

    companion object {
        const val BINDING_DSL_MODE = "__flowloomDslMode"
        const val BINDING_PARAMS = "__flowloomParams"
        const val MODE_INSPECT = "inspect"
        const val MODE_EXECUTE = "execute"
        private const val FUNCTION_CAPTURE_SPEC = "__flowloomCaptureSpec"
        private const val MAX_AGENT_TAGS = 16
        private const val MAX_AGENT_TAG_LENGTH = 64

        private val INSPECT_LIMITS = ScriptLimits(
            maxInstructions = 50_000L,
            timeout = Duration.ofMillis(500L)
        )

        /** DSL 前导脚本，源码位于 classpath:workflow/dsl-prelude.js */
        val DSL_PRELUDE: ScriptPrelude by lazy {
            val source = ClassPathResource("workflow/dsl-prelude.js")
                .inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            ScriptPrelude(source = source, sourceName = "<flowloom-workflow-dsl>")
        }
    }
}
