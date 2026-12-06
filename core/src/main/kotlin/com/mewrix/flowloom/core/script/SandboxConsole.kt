package com.mewrix.flowloom.core.script

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.time.Instant

/**
 * 为沙箱脚本提供受控的 `console` 日志收集器（带条数与单行长度限制）。
 */
class SandboxConsole(
    private val maxEntries: Int,
    private val maxLineChars: Int
) {
    private val entries = mutableListOf<ScriptLogEntry>()

    fun install(cx: Context, scope: Scriptable) {
        val consoleObj = cx.newObject(scope)
        ScriptableObject.putProperty(consoleObj, "debug", createLogFn(ScriptLogLevel.DEBUG))
        ScriptableObject.putProperty(consoleObj, "log", createLogFn(ScriptLogLevel.INFO))
        ScriptableObject.putProperty(consoleObj, "info", createLogFn(ScriptLogLevel.INFO))
        ScriptableObject.putProperty(consoleObj, "warn", createLogFn(ScriptLogLevel.WARN))
        ScriptableObject.putProperty(consoleObj, "error", createLogFn(ScriptLogLevel.ERROR))
        ScriptableObject.putProperty(scope, "console", consoleObj)
    }

    fun snapshot(): List<ScriptLogEntry> = entries.toList()

    private fun createLogFn(level: ScriptLogLevel): BaseFunction {
        return object : BaseFunction() {
            override fun getFunctionName(): String = level.name.lowercase()

            override fun call(
                cx: Context,
                scope: Scriptable,
                thisObj: Scriptable?,
                args: Array<Any?>
            ): Any? {
                (cx as? SandboxContext)?.checkBudget()
                if (entries.size < maxEntries) {
                    val message = args.joinToString(" ") { formatArg(it) }
                    val clipped = if (message.length > maxLineChars) {
                        message.substring(0, maxLineChars) + "..."
                    } else {
                        message
                    }
                    entries.add(ScriptLogEntry(level, clipped, Instant.now()))
                }
                return Undefined.instance
            }
        }
    }

    private fun formatArg(arg: Any?): String {
        return when (arg) {
            null -> "null"
            is Undefined -> "undefined"
            is CharSequence -> arg.toString()
            is Boolean, is Number -> arg.toString()
            else -> runCatching { JsValueCodec.toKotlinValue(arg).toString() }.getOrDefault("[Object]")
        }
    }
}
