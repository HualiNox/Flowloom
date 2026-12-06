package com.mewrix.flowloom.core.script

import com.mewrix.flowloom.core.script.properties.ScriptSandboxProperties
import org.mozilla.javascript.Context
import org.mozilla.javascript.EcmaError
import org.mozilla.javascript.EvaluatorException
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Script
import org.mozilla.javascript.ScriptableObject
import org.springframework.stereotype.Service
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections

/**
 * 纯 JVM 脚本沙箱执行引擎基础：
 * - 使用 Mozilla Rhino 解释模式运行 ES6 脚本，不引入任何外部二进制文件；
 * - 屏蔽 Java 类、反射、IO、网络、序列化与危险全局函数，仅通过显式注入暴露宿主能力；
 * - 强制限制源码体积、指令预算、墙钟超时、调用栈深度与日志缓冲；
 * - 内置 SHA-256 预编译 LRU 缓存，避免高频重复解析开销。
 */
@Service
class ScriptSandboxEngine(
    private val properties: ScriptSandboxProperties
) {
    private val contextFactory = SandboxContextFactory(properties)

    private val compiledCache: MutableMap<String, Script> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Script>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Script>?): Boolean {
                return size > properties.compiledCacheMaxEntries
            }
        }
    )

    /**
     * 校验脚本文本大小与基础语法，不实际执行脚本逻辑。
     */
    fun validate(source: String, sourceName: String = DEFAULT_SOURCE_NAME): ScriptValidationResult {
        val sizeBytes = source.toByteArray(StandardCharsets.UTF_8).size
        if (sizeBytes > properties.maxScriptBytes) {
            return ScriptValidationResult(
                valid = false,
                errorMessage = "Script source exceeds maximum size (${properties.maxScriptBytes} bytes)"
            )
        }
        return try {
            getOrCompile(source, sourceName)
            ScriptValidationResult(valid = true)
        } catch (ex: ScriptSandboxException) {
            ScriptValidationResult(
                valid = false,
                errorMessage = ex.message,
                line = ex.line,
                column = ex.column
            )
        }
    }

    /**
     * 在受限沙箱中执行脚本，返回转换后的纯 Kotlin 结果及采集到的日志。
     *
     * @param source ES6 脚本源码
     * @param bindings 注入到脚本全局作用域的值（仅允许基础类型、Map、List、[HostFunction] 等安全结构）
     * @param hostFunctions 注入到脚本全局作用域的受控宿主函数
     * @param limits 可选的单次执行收紧配额（不能高于全局配置上限）
     * @param sourceName 用于错误栈定位的脚本名称
     * @param preludes 在用户脚本之前注入同作用域执行的受控内置前导脚本
     */
    fun execute(
        source: String,
        bindings: Map<String, Any?> = emptyMap(),
        hostFunctions: Map<String, HostFunction> = emptyMap(),
        limits: ScriptLimits? = null,
        sourceName: String = DEFAULT_SOURCE_NAME,
        preludes: List<ScriptPrelude> = emptyList()
    ): ScriptExecutionResult {
        val sizeBytes = source.toByteArray(StandardCharsets.UTF_8).size
        if (sizeBytes > properties.maxScriptBytes) {
            throw ScriptSandboxException(
                errorCode = ScriptErrorCode.SCRIPT_TOO_LARGE,
                message = "Script source exceeds ${properties.maxScriptBytes} bytes"
            )
        }

        val effectiveMaxInstructions = minOf(
            properties.maxInstructions,
            limits?.maxInstructions ?: properties.maxInstructions
        )
        val effectiveTimeout = limits?.timeout?.let { requested ->
            if (requested < properties.executionTimeout) requested else properties.executionTimeout
        } ?: properties.executionTimeout

        val compiled = getOrCompile(source, sourceName)
        val compiledPreludes = preludes.map { prelude ->
            getOrCompile(prelude.source, prelude.sourceName)
        }
        val console = SandboxConsole(properties.maxLogEntries, properties.maxLogLineChars)
        val startNanos = System.nanoTime()

        val cx = contextFactory.enterContext() as SandboxContext
        cx.initBudget(effectiveMaxInstructions, effectiveTimeout.toNanos())

        return try {
            val scope = cx.initSafeStandardObjects()
            hardenGlobalScope(scope)
            console.install(cx, scope)

            for ((name, value) in bindings) {
                if (!isAllowedBindingName(name)) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_SECURITY_VIOLATION,
                        "Reserved global binding name: $name",
                        logs = console.snapshot()
                    )
                }
                val jsValue = JsValueCodec.toJsValue(value, cx, scope, properties.allowedJavaClasses)
                ScriptableObject.putProperty(scope, name, jsValue)
            }

            for ((name, fn) in hostFunctions) {
                if (!isAllowedBindingName(name)) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_SECURITY_VIOLATION,
                        "Reserved global host function name: $name",
                        logs = console.snapshot()
                    )
                }
                val jsFn = JsValueCodec.wrapHostFunction(name, fn, properties.allowedJavaClasses)
                ScriptableObject.putProperty(scope, name, jsFn)
            }

            for (preludeScript in compiledPreludes) {
                preludeScript.exec(cx, scope, scope)
            }

            val rawResult = compiled.exec(cx, scope, scope)
            val kotlinValue = JsValueCodec.toKotlinValue(rawResult)
            val durationMs = (System.nanoTime() - startNanos) / 1_000_000L

            ScriptExecutionResult(
                value = kotlinValue,
                logs = console.snapshot(),
                durationMs = durationMs,
                instructionsExecuted = cx.instructionsExecuted
            )
        } catch (err: SandboxTerminationError) {
            val code = cx.terminationErrorCode ?: err.errorCode
            throw ScriptSandboxException(
                errorCode = code,
                message = err.message ?: code.name,
                logs = console.snapshot(),
                cause = err
            )
        } catch (ex: ScriptSandboxException) {
            throw ScriptSandboxException(
                errorCode = ex.errorCode,
                message = ex.message,
                line = ex.line,
                column = ex.column,
                logs = console.snapshot(),
                cause = ex
            )
        } catch (ex: EvaluatorException) {
            val mappedCode = classifyEvaluatorException(ex)
            throw ScriptSandboxException(
                errorCode = mappedCode,
                message = ex.details() ?: ex.message ?: mappedCode.name,
                line = ex.lineNumber().takeIf { it > 0 },
                column = ex.columnNumber().takeIf { it > 0 },
                logs = console.snapshot(),
                cause = ex
            )
        } catch (ex: EcmaError) {
            throw ScriptSandboxException(
                errorCode = ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                message = ex.details() ?: ex.message ?: "Script runtime error",
                line = ex.lineNumber().takeIf { it > 0 },
                column = ex.columnNumber().takeIf { it > 0 },
                logs = console.snapshot(),
                cause = ex
            )
        } catch (ex: RhinoException) {
            throw ScriptSandboxException(
                errorCode = ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                message = ex.details() ?: ex.message ?: "Script execution failed",
                line = ex.lineNumber().takeIf { it > 0 },
                column = ex.columnNumber().takeIf { it > 0 },
                logs = console.snapshot(),
                cause = ex
            )
        } finally {
            Context.exit()
        }
    }

    private fun getOrCompile(source: String, sourceName: String): Script {
        if (properties.compiledCacheMaxEntries <= 0) {
            return compileFresh(source, sourceName)
        }
        val cacheKey = "${sha256Hex(source)}:$sourceName"
        compiledCache[cacheKey]?.let { return it }

        val compiled = compileFresh(source, sourceName)
        compiledCache[cacheKey] = compiled
        return compiled
    }

    private fun compileFresh(source: String, sourceName: String): Script {
        val cx = contextFactory.enterContext() as SandboxContext
        return try {
            cx.compileString(source, sourceName, 1, null)
        } catch (ex: EvaluatorException) {
            throw ScriptSandboxException(
                errorCode = ScriptErrorCode.SCRIPT_SYNTAX_ERROR,
                message = ex.details() ?: ex.message ?: "Syntax error",
                line = ex.lineNumber().takeIf { it > 0 },
                column = ex.columnNumber().takeIf { it > 0 },
                cause = ex
            )
        } catch (ex: RhinoException) {
            throw ScriptSandboxException(
                errorCode = ScriptErrorCode.SCRIPT_SYNTAX_ERROR,
                message = ex.details() ?: ex.message ?: "Syntax error",
                line = ex.lineNumber().takeIf { it > 0 },
                column = ex.columnNumber().takeIf { it > 0 },
                cause = ex
            )
        } finally {
            Context.exit()
        }
    }

    private fun hardenGlobalScope(scope: ScriptableObject) {
        for (symbol in ALWAYS_REMOVED_GLOBALS) {
            ScriptableObject.deleteProperty(scope, symbol)
        }
        if (!properties.allowEval) {
            ScriptableObject.deleteProperty(scope, "eval")
            ScriptableObject.deleteProperty(scope, "Function")
        }
    }

    private fun classifyEvaluatorException(ex: EvaluatorException): ScriptErrorCode {
        val msg = ex.details() ?: ex.message ?: ""
        return when {
            msg.contains("stack depth", ignoreCase = true) -> ScriptErrorCode.SCRIPT_STACK_OVERFLOW
            msg.contains("denied by sandbox", ignoreCase = true) ||
                    msg.contains("not visible", ignoreCase = true) ||
                    msg.contains("ClassShutter", ignoreCase = true) -> ScriptErrorCode.SCRIPT_SECURITY_VIOLATION

            else -> ScriptErrorCode.SCRIPT_RUNTIME_ERROR
        }
    }

    private fun isAllowedBindingName(name: String): Boolean {
        if (name.isBlank() || name in ALWAYS_REMOVED_GLOBALS || name == "console") {
            return false
        }
        if (!properties.allowEval && (name == "eval" || name == "Function")) {
            return false
        }
        return true
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val DEFAULT_SOURCE_NAME = "script.js"

        private val ALWAYS_REMOVED_GLOBALS = setOf(
            "Packages",
            "java",
            "javax",
            "org",
            "com",
            "edu",
            "net",
            "JavaAdapter",
            "JavaImporter",
            "importClass",
            "importPackage",
            "getClass",
            "uneval",
            "serialize",
            "deserialize",
            "load",
            "loadWithNewGlobal",
            "readFile",
            "readUrl",
            "runCommand",
            "quit",
            "print",
            "spawn",
            "sync",
            "gc"
        )
    }
}
