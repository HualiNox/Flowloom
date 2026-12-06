package com.mewrix.flowloom.core.script

import com.mewrix.flowloom.core.script.properties.ScriptSandboxProperties
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory

/**
 * 用于在指令计数或超时触发时强制中断脚本执行。
 * 继承自 [java.lang.Error]，确保 JS 内部的 `try / catch / finally` 无法拦截并吞掉中止信号。
 */
class SandboxTerminationError(
    val errorCode: ScriptErrorCode,
    message: String = errorCode.name
) : Error(message)

/**
 * 携带单次执行预算的沙箱上下文。
 */
class SandboxContext(factory: ContextFactory) : Context(factory) {
    var deadlineNanos: Long = Long.MAX_VALUE
    var maxInstructions: Long = Long.MAX_VALUE
    var instructionsExecuted: Long = 0L
    var terminationErrorCode: ScriptErrorCode? = null

    fun initBudget(maxInstructions: Long, timeoutNanos: Long) {
        this.maxInstructions = maxInstructions
        this.instructionsExecuted = 0L
        this.terminationErrorCode = null
        this.deadlineNanos = System.nanoTime() + timeoutNanos
    }

    fun checkBudget() {
        if (instructionsExecuted > maxInstructions) {
            terminationErrorCode = ScriptErrorCode.SCRIPT_INSTRUCTION_LIMIT
            throw SandboxTerminationError(ScriptErrorCode.SCRIPT_INSTRUCTION_LIMIT)
        }
        if (System.nanoTime() > deadlineNanos || Thread.currentThread().isInterrupted) {
            terminationErrorCode = ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT
            throw SandboxTerminationError(ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT)
        }
    }
}

/**
 * 隔离的 Rhino [ContextFactory]：
 * 1. 强制纯解释模式（`isInterpretedMode = true`），保证指令计数配额、栈深度限制有效且不生成动态 JVM 类；
 * 2. 启用 ES6 语法并禁用 Java 序列化、增强 Java 访问与动态作用域；
 * 3. 安装 [SandboxClassShutter] 与 [SandboxWrapFactory] 严格封锁 Java 库反射逃逸。
 */
class SandboxContextFactory(
    private val properties: ScriptSandboxProperties
) : ContextFactory() {

    private val classShutter = SandboxClassShutter(properties.allowedJavaClasses)
    private val wrapFactory = SandboxWrapFactory(classShutter)

    override fun makeContext(): Context {
        val cx = SandboxContext(this)
        cx.isInterpretedMode = true
        cx.languageVersion = Context.VERSION_ES6
        cx.setMaximumInterpreterStackDepth(properties.maxStackDepth)
        cx.instructionObserverThreshold = properties.instructionObserverThreshold
        cx.setClassShutter(classShutter)
        cx.wrapFactory = wrapFactory
        return cx
    }

    override fun hasFeature(cx: Context, featureIndex: Int): Boolean {
        return when (featureIndex) {
            Context.FEATURE_JAVA_SERIALIZATION,
            Context.FEATURE_ENHANCED_JAVA_ACCESS,
            Context.FEATURE_DYNAMIC_SCOPE,
            Context.FEATURE_NON_ECMA_GET_YEAR -> false

            else -> super.hasFeature(cx, featureIndex)
        }
    }

    override fun observeInstructionCount(cx: Context, instructionCount: Int) {
        val scx = cx as? SandboxContext ?: return
        scx.instructionsExecuted += instructionCount.toLong()
        scx.checkBudget()
    }
}
