package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.script.HostFunction

/**
 * 执行宿主扩展点：允许后续子系统（如 Agent RPC 能力桥接、状态存储、外部集成等）
 * 向单次脚本执行上下文安全注入全局绑定与受控宿主函数。
 */
interface ExecutionHostContributor {
    /** 合并顺序，数值越小越先注入（内置执行上下文保留符号始终拥有最高优先级）。 */
    val order: Int
        get() = 0

    /** 为当前运行注入只读或纯数据上下文绑定。 */
    fun contributeBindings(context: ExecutionContext): Map<String, Any?> = emptyMap()

    /** 为当前运行注入受控宿主函数。 */
    fun contributeFunctions(context: ExecutionContext): Map<String, HostFunction> = emptyMap()
}
