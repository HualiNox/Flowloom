package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.execution.ExecutionContext
import com.mewrix.flowloom.core.execution.ExecutionHostContributor
import com.mewrix.flowloom.core.script.HostFunction
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component

/**
 * 向工作流脚本注入按当前工作流隔离的 `kv` 持久化状态存储能力。
 */
@Component
class KvHostContributor(
    private val hostProperties: WorkflowHostProperties,
    private val kvStore: WorkflowKvStore
) : ExecutionHostContributor {

    override val order: Int = 30

    private val dtsContent: String by lazy {
        ClassPathResource(DTS_RESOURCE_PATH)
            .inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    override fun contributeBindings(context: ExecutionContext): Map<String, Any?> {
        if (!hostProperties.kv.enabled) {
            return emptyMap()
        }
        val taskId = context.taskId
        val kvApi = linkedMapOf<String, Any?>(
            "get" to HostFunction { args ->
                val key = requireKey(args.getOrNull(0), "kv.get")
                kvStore.get(taskId, key)
            },
            "set" to HostFunction { args ->
                val key = requireKey(args.getOrNull(0), "kv.set")
                val value = args.getOrNull(1)
                val ttlMs = (args.getOrNull(2) as? Number)?.toLong()
                kvStore.set(taskId, key, value, ttlMs)
                null
            },
            "delete" to HostFunction { args ->
                val key = requireKey(args.getOrNull(0), "kv.delete")
                kvStore.delete(taskId, key)
            },
            "has" to HostFunction { args ->
                val key = requireKey(args.getOrNull(0), "kv.has")
                kvStore.has(taskId, key)
            },
            "keys" to HostFunction { args ->
                val prefix = args.getOrNull(0)?.toString()
                kvStore.keys(taskId, prefix)
            },
            "increment" to HostFunction { args ->
                val key = requireKey(args.getOrNull(0), "kv.increment")
                val delta = (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0
                kvStore.increment(taskId, key, delta)
            }
        )
        return mapOf("kv" to kvApi)
    }

    override fun contributeTypeDeclarations(): String? =
        if (hostProperties.kv.enabled) dtsContent else null

    private fun requireKey(raw: Any?, label: String): String {
        val key = raw?.toString()?.trim()
        if (key.isNullOrEmpty()) {
            throw IllegalArgumentException("$label(key) requires a non-empty key")
        }
        return key
    }

    companion object {
        private const val DTS_RESOURCE_PATH = "workflow/host-dts/kv.d.ts"
    }
}
