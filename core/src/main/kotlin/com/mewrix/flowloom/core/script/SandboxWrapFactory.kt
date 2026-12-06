package com.mewrix.flowloom.core.script

import org.mozilla.javascript.Context
import org.mozilla.javascript.EvaluatorException
import org.mozilla.javascript.NativeJavaObject
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.WrapFactory
import org.mozilla.javascript.lc.type.TypeInfo
import org.mozilla.javascript.lc.type.TypeInfoFactory

/**
 * 沙箱对象包装器：
 * 1. 基础类型保持 JS 原生形态，不暴露 Java `String`/`Number`/`Boolean` 对象方法；
 * 2. 拦截未在 [SandboxClassShutter] 白名单内的任何 Java 对象与 `Class` 包装；
 * 3. 对白名单对象也隐藏 `getClass` / `class` 等反射入口，阻断反射逃逸链。
 */
class SandboxWrapFactory(
    private val classShutter: SandboxClassShutter
) : WrapFactory() {

    init {
        isJavaPrimitiveWrap = false
    }

    override fun wrapAsJavaObject(
        cx: Context,
        scope: Scriptable,
        javaObject: Any?,
        staticType: Class<*>?
    ): Scriptable {
        val typeInfo = if (staticType != null) {
            TypeInfoFactory.get(scope).create(staticType)
        } else {
            TypeInfo.NONE
        }
        return wrapAsJavaObject(cx, scope, javaObject, typeInfo)
    }

    override fun wrapAsJavaObject(
        cx: Context,
        scope: Scriptable,
        javaObject: Any?,
        staticType: TypeInfo
    ): Scriptable {
        if (javaObject == null) {
            throw EvaluatorException("Null Java object cannot be wrapped in sandbox")
        }
        val className = javaObject.javaClass.name
        if (!classShutter.visibleToScripts(className)) {
            throw EvaluatorException("Access to Java class '$className' is denied by sandbox")
        }
        return SandboxNativeJavaObject(scope, javaObject, staticType)
    }

    override fun wrapJavaClass(
        cx: Context,
        scope: Scriptable,
        javaClass: Class<*>
    ): Scriptable {
        throw EvaluatorException("Direct access to Java class '${javaClass.name}' is denied by sandbox")
    }

    private class SandboxNativeJavaObject(
        scope: Scriptable,
        javaObject: Any,
        staticType: TypeInfo
    ) : NativeJavaObject(scope, javaObject, staticType) {
        override fun has(name: String, start: Scriptable): Boolean {
            if (isBlockedProperty(name)) {
                return false
            }
            return super.has(name, start)
        }

        override fun get(name: String, start: Scriptable): Any {
            if (isBlockedProperty(name)) {
                return Scriptable.NOT_FOUND
            }
            return super.get(name, start)
        }

        private fun isBlockedProperty(name: String): Boolean {
            return name == "getClass" || name == "class" || name == "notify" ||
                    name == "notifyAll" || name == "wait"
        }
    }
}
