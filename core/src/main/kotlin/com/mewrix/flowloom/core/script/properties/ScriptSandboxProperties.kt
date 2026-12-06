package com.mewrix.flowloom.core.script.properties

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 脚本沙箱运行时与库权限限制配置。
 *
 * @property maxScriptBytes 单份脚本源码最大允许字节数
 * @property maxInstructions 单次执行允许的最大字节码指令数（防止死循环）
 * @property instructionObserverThreshold 每执行多少条指令触发一次配额与超时检查
 * @property executionTimeout 单次执行最大墙钟耗时
 * @property maxStackDepth 解释器最大调用栈深度（防止无限递归）
 * @property maxLogEntries 单次执行允许收集的最大 `console` 日志条数
 * @property maxLogLineChars 单条 `console` 日志最大字符数
 * @property compiledCacheMaxEntries 预编译脚本 LRU 缓存最大条目数
 * @property allowEval 是否允许脚本使用全局 `eval` 或 `Function` 动态生成代码，默认禁用
 * @property allowedJavaClasses 允许脚本通过 LiveConnect 访问的 Java 类全限定名白名单，默认完全禁用
 */
@ConfigurationProperties(prefix = "flowloom.script.sandbox")
data class ScriptSandboxProperties(
    val maxScriptBytes: Int = 65_536,
    val maxInstructions: Long = 500_000L,
    val instructionObserverThreshold: Int = 10_000,
    val executionTimeout: Duration = Duration.ofSeconds(3),
    val maxStackDepth: Int = 64,
    val maxLogEntries: Int = 200,
    val maxLogLineChars: Int = 1_024,
    val compiledCacheMaxEntries: Int = 256,
    val allowEval: Boolean = false,
    val allowedJavaClasses: Set<String> = emptySet()
) {
    init {
        require(maxScriptBytes > 0) { "flowloom.script.sandbox.max-script-bytes must be positive" }
        require(maxInstructions > 0) { "flowloom.script.sandbox.max-instructions must be positive" }
        require(instructionObserverThreshold in 1..maxInstructions) {
            "flowloom.script.sandbox.instruction-observer-threshold must be in 1..maxInstructions"
        }
        require(!executionTimeout.isNegative && !executionTimeout.isZero) {
            "flowloom.script.sandbox.execution-timeout must be positive"
        }
        require(maxStackDepth > 0) { "flowloom.script.sandbox.max-stack-depth must be positive" }
        require(maxLogEntries >= 0) { "flowloom.script.sandbox.max-log-entries must be non-negative" }
        require(maxLogLineChars > 0) { "flowloom.script.sandbox.max-log-line-chars must be positive" }
        require(compiledCacheMaxEntries >= 0) {
            "flowloom.script.sandbox.compiled-cache-max-entries must be non-negative"
        }
    }
}
