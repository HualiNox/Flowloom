package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.execution.dto.WorkflowDslMetadataDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerDto
import com.mewrix.flowloom.core.execution.dto.WorkflowTriggerType
import com.mewrix.flowloom.core.execution.properties.ExecutionProperties
import com.mewrix.flowloom.core.script.HostFunction
import com.mewrix.flowloom.core.script.ScriptLimits
import com.mewrix.flowloom.core.script.ScriptPrelude
import com.mewrix.flowloom.core.script.ScriptSandboxEngine
import com.mewrix.flowloom.core.script.ScriptSandboxException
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
 * - 支持在不执行业务步骤副作用的 `inspect` 模式下提取触发器、策略、超时与步骤清单；
 * - 在 `execute` 模式下构建统一 `ctx` 并顺序编排执行工作流步骤，同时保持用户源码行号零偏移。
 */
@Service
class WorkflowDslRuntime(
    private val scriptSandboxEngine: ScriptSandboxEngine,
    private val executionProperties: ExecutionProperties
) {

    /**
     * 校验脚本文本并在检测到 `defineWorkflow(...)` 时提取结构化工作流元数据。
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

        return WorkflowDslMetadataDto(
            id = id,
            name = name,
            trigger = triggerDto,
            overlapPolicy = overlapPolicy,
            maxConcurrentRuns = maxConcurrentRuns,
            enabled = enabled,
            timeoutMs = timeoutMs,
            maxInstructions = maxInstructions,
            defaultBindings = defaultBindings,
            steps = steps
        )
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

        private val INSPECT_LIMITS = ScriptLimits(
            maxInstructions = 50_000L,
            timeout = Duration.ofMillis(500L)
        )

        private const val DSL_PRELUDE_SOURCE = """
(function (global) {
  var mode = global.__flowloomDslMode || 'execute';
  var runtimeParams = global.__flowloomParams || {};
  var captureSpec = typeof global.__flowloomCaptureSpec === 'function' ? global.__flowloomCaptureSpec : null;
  var execMeta = global.execution || { runId: '', taskId: '', triggerSource: 'MANUAL', chainDepth: 0, event: null };
  var emitFn = typeof global.emitEvent === 'function' ? global.emitEvent : function () { return 0; };
  var triggerFn = typeof global.triggerTask === 'function' ? global.triggerTask : function () { return null; };
  var consoleObj = global.console || {
    debug: function () {},
    log: function () {},
    info: function () {},
    warn: function () {},
    error: function () {}
  };

  try { delete global.__flowloomDslMode; } catch (e) {}
  try { delete global.__flowloomParams; } catch (e) {}
  try { delete global.__flowloomCaptureSpec; } catch (e) {}

  function isPlainObject(val) {
    return val !== null && typeof val === 'object' && !Array.isArray(val);
  }

  function isPositiveInt(val) {
    return typeof val === 'number' && isFinite(val) && Math.floor(val) === val && val > 0;
  }

  function isNonNegativeInt(val) {
    return typeof val === 'number' && isFinite(val) && Math.floor(val) === val && val >= 0;
  }

  var triggerApi = Object.freeze({
    manual: function () {
      return Object.freeze({ type: 'MANUAL' });
    },
    interval: function (everyMs, initialDelayMs) {
      if (typeof everyMs !== 'number' || !isFinite(everyMs) || everyMs <= 0) {
        throw new Error('trigger.interval(everyMs) requires a positive number');
      }
      var delay = initialDelayMs === undefined ? 0 : initialDelayMs;
      if (typeof delay !== 'number' || !isFinite(delay) || delay < 0) {
        throw new Error('trigger.interval initialDelayMs must be non-negative');
      }
      return Object.freeze({
        type: 'INTERVAL',
        everyMs: Math.floor(everyMs),
        initialDelayMs: Math.floor(delay)
      });
    },
    cron: function (expression, zoneId) {
      if (typeof expression !== 'string' || !expression.trim()) {
        throw new Error('trigger.cron(expression) requires a non-empty cron string');
      }
      if (zoneId !== undefined && zoneId !== null && typeof zoneId !== 'string') {
        throw new Error('trigger.cron zoneId must be a string');
      }
      return Object.freeze({
        type: 'CRON',
        cronExpression: expression.trim(),
        zoneId: typeof zoneId === 'string' && zoneId.trim() ? zoneId.trim() : null
      });
    },
    event: function (eventType) {
      if (typeof eventType !== 'string' || !eventType.trim()) {
        throw new Error('trigger.event(eventType) requires a non-empty event type');
      }
      return Object.freeze({
        type: 'EVENT',
        eventType: eventType.trim()
      });
    }
  });

  function step(name, handler, options) {
    if (typeof name !== 'string' || !name.trim()) {
      throw new Error('step(name, handler) requires a non-empty step name');
    }
    if (typeof handler !== 'function') {
      throw new Error('step("' + name.trim() + '") requires a handler function');
    }
    var opts = options === undefined ? {} : options;
    if (!isPlainObject(opts)) {
      throw new Error('step("' + name.trim() + '") options must be an object');
    }
    if (opts.when !== undefined && typeof opts.when !== 'function') {
      throw new Error('step("' + name.trim() + '").when must be a function');
    }
    if (opts.continueOnError !== undefined && typeof opts.continueOnError !== 'boolean') {
      throw new Error('step("' + name.trim() + '").continueOnError must be a boolean');
    }
    return Object.freeze({
      __flowloomStep: true,
      name: name.trim(),
      run: handler,
      when: opts.when,
      continueOnError: Boolean(opts.continueOnError)
    });
  }

  function normalizeTrigger(rawTrigger) {
    if (rawTrigger === undefined) {
      return null;
    }
    if (!isPlainObject(rawTrigger) || typeof rawTrigger.type !== 'string') {
      throw new Error('workflow.trigger must be created via trigger.* or contain a valid type');
    }
    var type = rawTrigger.type.trim().toUpperCase();
    if (type === 'MANUAL') {
      return { type: 'MANUAL' };
    }
    if (type === 'INTERVAL') {
      if (!isPositiveInt(rawTrigger.everyMs)) {
        throw new Error('trigger.everyMs must be a positive integer');
      }
      var delay = rawTrigger.initialDelayMs === undefined || rawTrigger.initialDelayMs === null ? 0 : rawTrigger.initialDelayMs;
      if (!isNonNegativeInt(delay)) {
        throw new Error('trigger.initialDelayMs must be a non-negative integer');
      }
      return { type: 'INTERVAL', everyMs: rawTrigger.everyMs, initialDelayMs: delay };
    }
    if (type === 'CRON') {
      if (typeof rawTrigger.cronExpression !== 'string' || !rawTrigger.cronExpression.trim()) {
        throw new Error('trigger.cronExpression must be a non-empty string');
      }
      return {
        type: 'CRON',
        cronExpression: rawTrigger.cronExpression.trim(),
        zoneId: typeof rawTrigger.zoneId === 'string' && rawTrigger.zoneId.trim() ? rawTrigger.zoneId.trim() : null
      };
    }
    if (type === 'EVENT') {
      if (typeof rawTrigger.eventType !== 'string' || !rawTrigger.eventType.trim()) {
        throw new Error('trigger.eventType must be a non-empty string');
      }
      return { type: 'EVENT', eventType: rawTrigger.eventType.trim() };
    }
    throw new Error('Unsupported trigger.type: ' + rawTrigger.type);
  }

  var workflowDefined = false;

  function defineWorkflow(spec) {
    if (workflowDefined) {
      throw new Error('defineWorkflow() can only be called once per workflow script');
    }
    workflowDefined = true;

    if (!isPlainObject(spec)) {
      throw new Error('defineWorkflow(spec) requires a configuration object');
    }

    if (spec.id !== undefined && spec.id !== null && typeof spec.id !== 'string') {
      throw new Error('workflow.id must be a string');
    }
    if (spec.name !== undefined) {
      if (typeof spec.name !== 'string' || !spec.name.trim()) {
        throw new Error('workflow.name must be a non-empty string');
      }
    }
    if (spec.overlap !== undefined && spec.overlap !== null && spec.overlap !== 'SKIP' && spec.overlap !== 'ALLOW_PARALLEL') {
      throw new Error('workflow.overlap must be "SKIP" or "ALLOW_PARALLEL"');
    }
    if (spec.maxConcurrentRuns !== undefined && spec.maxConcurrentRuns !== null && !isPositiveInt(spec.maxConcurrentRuns)) {
      throw new Error('workflow.maxConcurrentRuns must be a positive integer');
    }
    if (spec.enabled !== undefined && spec.enabled !== null && typeof spec.enabled !== 'boolean') {
      throw new Error('workflow.enabled must be a boolean');
    }
    if (spec.timeoutMs !== undefined && spec.timeoutMs !== null && !isPositiveInt(spec.timeoutMs)) {
      throw new Error('workflow.timeoutMs must be a positive integer');
    }
    if (spec.maxInstructions !== undefined && spec.maxInstructions !== null && !isPositiveInt(spec.maxInstructions)) {
      throw new Error('workflow.maxInstructions must be a positive integer');
    }
    if (spec.bindings !== undefined && spec.bindings !== null && !isPlainObject(spec.bindings)) {
      throw new Error('workflow.bindings must be a plain object');
    }

    var hasRun = typeof spec.run === 'function';
    var hasSteps = Array.isArray(spec.steps);
    if (spec.run !== undefined && !hasRun) {
      throw new Error('workflow.run must be a function');
    }
    if (spec.steps !== undefined && !hasSteps) {
      throw new Error('workflow.steps must be an array of step(...)');
    }
    if (!hasRun && (!hasSteps || spec.steps.length === 0)) {
      throw new Error('defineWorkflow() requires either a run(ctx) function or a non-empty steps array');
    }
    if (hasRun && hasSteps && spec.steps.length > 0) {
      throw new Error('defineWorkflow() cannot specify both run(ctx) and steps');
    }

    var normalizedSteps = [];
    var stepNames = [];
    if (hasSteps) {
      for (var i = 0; i < spec.steps.length; i++) {
        var st = spec.steps[i];
        if (!isPlainObject(st) || typeof st.name !== 'string' || !st.name.trim() || typeof st.run !== 'function') {
          throw new Error('Each item in workflow.steps must be created via step(name, handler)');
        }
        if (st.when !== undefined && typeof st.when !== 'function') {
          throw new Error('Step "' + st.name + '".when must be a function');
        }
        var trimmedName = st.name.trim();
        normalizedSteps.push({
          name: trimmedName,
          run: st.run,
          when: st.when,
          continueOnError: Boolean(st.continueOnError)
        });
        stepNames.push(trimmedName);
      }
    }

    var normalizedTrigger = normalizeTrigger(spec.trigger);
    var defaultBindings = {};
    if (isPlainObject(spec.bindings)) {
      var bKeys = Object.keys(spec.bindings);
      for (var bi = 0; bi < bKeys.length; bi++) {
        var bk = bKeys[bi];
        defaultBindings[bk] = spec.bindings[bk];
      }
    }

    if (mode === 'inspect') {
      if (captureSpec) {
        captureSpec({
          id: typeof spec.id === 'string' && spec.id.trim() ? spec.id.trim() : null,
          name: typeof spec.name === 'string' && spec.name.trim() ? spec.name.trim() : null,
          trigger: normalizedTrigger,
          overlapPolicy: spec.overlap || null,
          maxConcurrentRuns: spec.maxConcurrentRuns != null ? spec.maxConcurrentRuns : null,
          enabled: typeof spec.enabled === 'boolean' ? spec.enabled : null,
          timeoutMs: spec.timeoutMs != null ? spec.timeoutMs : null,
          maxInstructions: spec.maxInstructions != null ? spec.maxInstructions : null,
          defaultBindings: defaultBindings,
          steps: stepNames
        });
      }
      return undefined;
    }

    var mergedParams = {};
    var dk = Object.keys(defaultBindings);
    for (var di = 0; di < dk.length; di++) {
      mergedParams[dk[di]] = defaultBindings[dk[di]];
    }
    if (isPlainObject(runtimeParams)) {
      var rk = Object.keys(runtimeParams);
      for (var ri = 0; ri < rk.length; ri++) {
        mergedParams[rk[ri]] = runtimeParams[rk[ri]];
      }
    }

    var stepOutputs = {};
    var ctx = {
      runId: execMeta.runId,
      taskId: execMeta.taskId,
      triggerSource: execMeta.triggerSource,
      chainDepth: execMeta.chainDepth,
      event: execMeta.event,
      params: mergedParams,
      steps: stepOutputs,
      log: consoleObj,
      emit: function (eventType, payload) {
        return emitFn(eventType, payload);
      },
      triggerTask: function (targetTaskId, bindings) {
        return triggerFn(targetTaskId, bindings);
      }
    };

    if (hasRun) {
      return spec.run(ctx);
    }

    var current = undefined;
    for (var si = 0; si < normalizedSteps.length; si++) {
      var stepDef = normalizedSteps[si];
      if (typeof stepDef.when === 'function' && !stepDef.when(ctx, current)) {
        continue;
      }
      try {
        current = stepDef.run(ctx, current);
        stepOutputs[stepDef.name] = current;
      } catch (err) {
        var errMsg = err && err.message ? String(err.message) : String(err);
        if (stepDef.continueOnError) {
          consoleObj.warn('Step [' + stepDef.name + '] ignored error:', errMsg);
          current = { skippedError: errMsg };
          stepOutputs[stepDef.name] = current;
        } else {
          throw new Error('Step [' + stepDef.name + '] failed: ' + errMsg);
        }
      }
    }
    return current;
  }

  Object.defineProperty(global, 'trigger', { value: triggerApi, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'step', { value: step, enumerable: false, writable: false, configurable: false });
  Object.defineProperty(global, 'defineWorkflow', { value: defineWorkflow, enumerable: false, writable: false, configurable: false });
})(this);
"""

        val DSL_PRELUDE = ScriptPrelude(
            source = DSL_PRELUDE_SOURCE,
            sourceName = "<flowloom-workflow-dsl>"
        )
    }
}
