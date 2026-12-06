package com.mewrix.flowloom.core.script

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Callable
import org.mozilla.javascript.Context
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.util.IdentityHashMap

/**
 * Kotlin 与 Rhino JS 之间的安全双向值转换器。
 * 宿主向脚本注入的数据全部转换为纯 JS 原生对象/数组/基础值或显式 [HostFunction]，
 * 避免向脚本侧泄漏裸 Java 对象实例。
 */
object JsValueCodec {

    private const val MAX_CONVERT_DEPTH = 64
    private const val MAX_COLLECTION_ELEMENTS = 100_000

    fun toJsValue(
        value: Any?,
        cx: Context,
        scope: Scriptable,
        allowedJavaClasses: Set<String> = emptySet(),
        depth: Int = 0,
        seen: IdentityHashMap<Any, Scriptable> = IdentityHashMap()
    ): Any? {
        if (depth > MAX_CONVERT_DEPTH) {
            throw ScriptSandboxException(
                ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                "Value nesting depth exceeds limit ($MAX_CONVERT_DEPTH)"
            )
        }
        return when (value) {
            null -> null
            is Undefined -> Undefined.instance
            is Boolean -> value
            is CharSequence -> value.toString()
            is Char -> value.toString()
            is Int -> value
            is Short -> value.toInt()
            is Byte -> value.toInt()
            is Double -> value
            is Float -> value.toDouble()
            is Long -> {
                if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                    value.toInt()
                } else {
                    value.toDouble()
                }
            }

            is Number -> value.toDouble()
            is HostFunction -> wrapHostFunction("<host>", value, allowedJavaClasses)
            is Scriptable -> value
            is Map<*, *> -> {
                seen[value]?.let { return it }
                val jsObj = cx.newObject(scope)
                seen[value] = jsObj
                var count = 0
                for ((k, v) in value) {
                    if (++count > MAX_COLLECTION_ELEMENTS) {
                        throw ScriptSandboxException(
                            ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                            "Map size exceeds limit ($MAX_COLLECTION_ELEMENTS)"
                        )
                    }
                    val key = k?.toString() ?: continue
                    ScriptableObject.putProperty(
                        jsObj,
                        key,
                        toJsValue(v, cx, scope, allowedJavaClasses, depth + 1, seen)
                    )
                }
                jsObj
            }

            is Iterable<*> -> {
                seen[value]?.let { return it }
                val list = value.toList()
                if (list.size > MAX_COLLECTION_ELEMENTS) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                        "Collection size exceeds limit ($MAX_COLLECTION_ELEMENTS)"
                    )
                }
                val elements = Array<Any?>(list.size) { idx ->
                    toJsValue(list[idx], cx, scope, allowedJavaClasses, depth + 1, seen)
                }
                val jsArr = cx.newArray(scope, elements)
                seen[value] = jsArr
                jsArr
            }

            is Array<*> -> {
                seen[value]?.let { return it }
                if (value.size > MAX_COLLECTION_ELEMENTS) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                        "Array size exceeds limit ($MAX_COLLECTION_ELEMENTS)"
                    )
                }
                val elements = Array<Any?>(value.size) { idx ->
                    toJsValue(value[idx], cx, scope, allowedJavaClasses, depth + 1, seen)
                }
                val jsArr = cx.newArray(scope, elements)
                seen[value] = jsArr
                jsArr
            }

            else -> {
                val className = value.javaClass.name
                if (className in allowedJavaClasses && !SandboxClassShutter.isAlwaysBlocked(className)) {
                    Context.javaToJS(value, scope)
                } else {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_SECURITY_VIOLATION,
                        "Disallowed Java binding type: $className"
                    )
                }
            }
        }
    }

    fun wrapHostFunction(
        name: String,
        hostFunction: HostFunction,
        allowedJavaClasses: Set<String> = emptySet()
    ): BaseFunction {
        return object : BaseFunction() {
            override fun getFunctionName(): String = name

            override fun call(
                cx: Context,
                scope: Scriptable,
                thisObj: Scriptable?,
                args: Array<Any?>
            ): Any? {
                val scx = cx as? SandboxContext
                scx?.checkBudget()
                val kotlinArgs = args.map { toKotlinValue(it) }
                val result = try {
                    hostFunction.call(kotlinArgs)
                } catch (ex: SandboxTerminationError) {
                    throw ex
                } catch (ex: InterruptedException) {
                    Thread.currentThread().interrupt()
                    scx?.terminationErrorCode = ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT
                    throw SandboxTerminationError(
                        ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT,
                        "Script execution interrupted"
                    )
                } catch (ex: ScriptSandboxException) {
                    scx?.checkBudget()
                    if (ex.errorCode == ScriptErrorCode.SCRIPT_EXECUTION_TIMEOUT ||
                        ex.errorCode == ScriptErrorCode.SCRIPT_INSTRUCTION_LIMIT ||
                        ex.errorCode == ScriptErrorCode.SCRIPT_SECURITY_VIOLATION
                    ) {
                        scx?.terminationErrorCode = ex.errorCode
                        throw SandboxTerminationError(ex.errorCode, ex.message)
                    }
                    throw Context.reportRuntimeError(ex.message)
                } catch (ex: Exception) {
                    scx?.checkBudget()
                    throw Context.reportRuntimeError(ex.message ?: "Host function '$name' failed")
                }
                scx?.checkBudget()
                return toJsValue(result, cx, scope, allowedJavaClasses)
            }
        }
    }

    fun toKotlinValue(
        value: Any?,
        depth: Int = 0,
        seen: IdentityHashMap<Any, Boolean> = IdentityHashMap()
    ): Any? {
        if (depth > MAX_CONVERT_DEPTH) {
            throw ScriptSandboxException(
                ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                "Return value nesting depth exceeds limit ($MAX_CONVERT_DEPTH)"
            )
        }
        return when (value) {
            null, is Undefined -> null
            is Boolean -> value
            is CharSequence -> value.toString()
            is Int -> value.toLong()
            is Long -> value
            is Double -> normalizeNumber(value)
            is Float -> normalizeNumber(value.toDouble())
            is Number -> normalizeNumber(value.toDouble())
            is NativeArray -> {
                if (seen.containsKey(value)) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                        "Circular reference detected in script return array"
                    )
                }
                val length = value.length
                if (length > MAX_COLLECTION_ELEMENTS) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                        "Return array length exceeds limit ($MAX_COLLECTION_ELEMENTS)"
                    )
                }
                seen[value] = true
                try {
                    val size = length.toInt()
                    List(size) { idx ->
                        toKotlinValue(ScriptableObject.getProperty(value, idx), depth + 1, seen)
                    }
                } finally {
                    seen.remove(value)
                }
            }

            is Callable -> "<function>"
            is Scriptable -> {
                if (seen.containsKey(value)) {
                    throw ScriptSandboxException(
                        ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                        "Circular reference detected in script return object"
                    )
                }
                seen[value] = true
                try {
                    val ids = value.ids
                    if (ids.size > MAX_COLLECTION_ELEMENTS) {
                        throw ScriptSandboxException(
                            ScriptErrorCode.SCRIPT_RUNTIME_ERROR,
                            "Return object key count exceeds limit ($MAX_COLLECTION_ELEMENTS)"
                        )
                    }
                    val map = LinkedHashMap<String, Any?>(ids.size)
                    for (id in ids) {
                        val key = id.toString()
                        val prop = ScriptableObject.getProperty(value, key)
                        if (prop !== Scriptable.NOT_FOUND && prop !is Callable) {
                            map[key] = toKotlinValue(prop, depth + 1, seen)
                        }
                    }
                    map
                } finally {
                    seen.remove(value)
                }
            }

            else -> value.toString()
        }
    }

    private fun normalizeNumber(number: Double): Any {
        if (!number.isFinite()) {
            return number
        }
        val truncated = number.toLong()
        return if (truncated.toDouble() == number && number != -0.0) {
            truncated
        } else {
            number
        }
    }
}
