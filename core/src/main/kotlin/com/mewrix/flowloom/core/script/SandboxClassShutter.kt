package com.mewrix.flowloom.core.script

import org.mozilla.javascript.ClassShutter

/**
 * 严格白名单制的 Java 类访问过滤器。
 * 默认拒绝全部 Java 类；即使显式配置白名单，也会强制屏蔽反射、进程、IO、网络、线程及 JDK 内部类。
 */
class SandboxClassShutter(
    allowedClasses: Set<String> = emptySet()
) : ClassShutter {

    private val allowedSet: Set<String> = allowedClasses
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !isAlwaysBlocked(it) }
        .toSet()

    override fun visibleToScripts(fullClassName: String): Boolean {
        if (isAlwaysBlocked(fullClassName)) {
            return false
        }
        return fullClassName in allowedSet
    }

    companion object {
        private val BLOCKED_EXACT_CLASSES = setOf(
            "java.lang.Object",
            "java.lang.Class",
            "java.lang.ClassLoader",
            "java.lang.Module",
            "java.lang.ModuleLayer",
            "java.lang.Package",
            "java.lang.Process",
            "java.lang.ProcessBuilder",
            "java.lang.ProcessHandle",
            "java.lang.Runtime",
            "java.lang.RuntimePermission",
            "java.lang.SecurityManager",
            "java.lang.StackWalker",
            "java.lang.System",
            "java.lang.Thread",
            "java.lang.ThreadGroup",
            "java.lang.ThreadLocal",
            "java.lang.InheritableThreadLocal",
            "java.lang.ScopedValue"
        )

        private val BLOCKED_PREFIXES = listOf(
            "java.lang.reflect.",
            "java.lang.invoke.",
            "java.lang.foreign.",
            "java.lang.instrument.",
            "java.lang.management.",
            "java.io.",
            "java.nio.",
            "java.net.",
            "java.rmi.",
            "java.security.",
            "java.sql.",
            "javax.script.",
            "javax.naming.",
            "javax.management.",
            "javax.sql.",
            "sun.",
            "com.sun.",
            "jdk.",
            "org.mozilla.javascript.",
            "org.springframework."
        )

        fun isAlwaysBlocked(className: String): Boolean {
            if (className in BLOCKED_EXACT_CLASSES) {
                return true
            }
            return BLOCKED_PREFIXES.any { className.startsWith(it) }
        }
    }
}
