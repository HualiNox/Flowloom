package com.mewrix.flowloom.core.script

import java.time.Duration
import java.time.Instant

/**
 * 宿主向沙箱脚本注入的受控函数接口。
 */
fun interface HostFunction {
    fun call(args: List<Any?>): Any?
}

/**
 * 在用户脚本之前注入到同一隔离作用域执行的内置 ES6 运行时前导脚本。
 *
 * @property source 前导 ES6 脚本源码
 * @property sourceName 预编译缓存与错误定位名称
 */
data class ScriptPrelude(
    val source: String,
    val sourceName: String
)

/**
 * 单次脚本执行可附加的资源收紧限制（不允许超过全局安全上限）。
 *
 * @property maxInstructions 单次指令预算上限
 * @property timeout 单次最大执行时长
 */
data class ScriptLimits(
    val maxInstructions: Long? = null,
    val timeout: Duration? = null
) {
    init {
        require(maxInstructions == null || maxInstructions > 0) {
            "maxInstructions must be positive"
        }
        require(timeout == null || (!timeout.isNegative && !timeout.isZero)) {
            "timeout must be positive"
        }
    }
}

/**
 * 脚本日志级别。
 */
enum class ScriptLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}

/**
 * 沙箱内 `console` 采集到的单条日志。
 */
data class ScriptLogEntry(
    val level: ScriptLogLevel,
    val message: String,
    val timestamp: Instant
)

/**
 * 脚本执行结果。
 */
data class ScriptExecutionResult(
    val value: Any?,
    val logs: List<ScriptLogEntry>,
    val durationMs: Long,
    val instructionsExecuted: Long
)

/**
 * 脚本语法校验结果。
 */
data class ScriptValidationResult(
    val valid: Boolean,
    val errorMessage: String? = null,
    val line: Int? = null,
    val column: Int? = null
)

/**
 * 沙箱执行或校验异常。
 */
class ScriptSandboxException(
    val errorCode: ScriptErrorCode,
    override val message: String,
    val line: Int? = null,
    val column: Int? = null,
    val logs: List<ScriptLogEntry> = emptyList(),
    cause: Throwable? = null
) : RuntimeException(message, cause)
