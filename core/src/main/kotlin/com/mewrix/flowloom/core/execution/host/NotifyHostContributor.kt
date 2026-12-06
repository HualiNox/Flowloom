package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.execution.ExecutionContext
import com.mewrix.flowloom.core.execution.ExecutionHostContributor
import com.mewrix.flowloom.core.script.HostFunction
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * 向工作流脚本注入全局 `notify` 通知与 Webhook 推送能力（复用 [WorkflowHttpClient] 的 SSRF 防护与超时约束）。
 */
@Component
class NotifyHostContributor(
    private val hostProperties: WorkflowHostProperties,
    private val httpClient: WorkflowHttpClient
) : ExecutionHostContributor {

    override val order: Int = 20

    private val dtsContent: String by lazy {
        ClassPathResource(DTS_RESOURCE_PATH)
            .inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    override fun contributeBindings(context: ExecutionContext): Map<String, Any?> {
        if (!hostProperties.notify.enabled) {
            return emptyMap()
        }
        val notifyApi = linkedMapOf<String, Any?>(
            "send" to HostFunction { args ->
                val options = asStringMap(args.getOrNull(0), "notify.send options")
                val channel = options["channel"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val directUrl = options["url"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val targetUrl = when {
                    directUrl != null -> directUrl
                    channel != null -> hostProperties.notify.channels[channel]
                        ?: throw IllegalArgumentException("Unknown notify channel: $channel")

                    else -> throw IllegalArgumentException("notify.send requires either 'channel' or 'url'")
                }
                val text = options["text"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("notify.send requires a non-empty 'text'")
                val title = options["title"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val level = options["level"]?.toString()?.lowercase()?.takeIf { it in VALID_LEVELS } ?: "info"
                val extra = options["extra"] as? Map<*, *>
                val headers = asStringHeaders(options["headers"])
                val timeoutMs = (options["timeoutMs"] as? Number)?.toLong()

                val payload = linkedMapOf<String, Any?>(
                    "source" to "flowloom",
                    "level" to level,
                    "title" to title,
                    "text" to text,
                    "content" to if (title != null) "[$title] $text" else text,
                    "taskId" to context.taskId,
                    "runId" to context.runId,
                    "timestamp" to Instant.now().toString()
                )
                if (extra != null && extra.isNotEmpty()) {
                    payload["extra"] = extra
                }

                val res = httpClient.execute(
                    context = context,
                    method = "POST",
                    rawUrl = targetUrl,
                    headers = headers,
                    body = payload,
                    timeoutMs = timeoutMs
                )
                linkedMapOf<String, Any?>(
                    "ok" to res.ok,
                    "status" to res.status,
                    "channel" to channel,
                    "body" to res.text.take(MAX_BODY_PREVIEW_CHARS)
                )
            },
            "webhook" to HostFunction { args ->
                val url = args.getOrNull(0)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalArgumentException("notify.webhook(url, payload) requires a non-empty url")
                val payload = asStringMap(args.getOrNull(1), "notify.webhook payload")
                val options = asOptionalStringMap(args.getOrNull(2), "notify.webhook options")
                val headers = asStringHeaders(options["headers"])
                val timeoutMs = (options["timeoutMs"] as? Number)?.toLong()

                val res = httpClient.execute(
                    context = context,
                    method = "POST",
                    rawUrl = url,
                    headers = headers,
                    body = payload,
                    timeoutMs = timeoutMs
                )
                linkedMapOf<String, Any?>(
                    "ok" to res.ok,
                    "status" to res.status,
                    "channel" to null,
                    "body" to res.text.take(MAX_BODY_PREVIEW_CHARS)
                )
            },
            "channels" to HostFunction {
                hostProperties.notify.channels.keys.sorted()
            }
        )
        return mapOf("notify" to notifyApi)
    }

    override fun contributeTypeDeclarations(): String? =
        if (hostProperties.notify.enabled) dtsContent else null

    private fun asStringMap(raw: Any?, label: String): Map<String, Any?> {
        val map = raw as? Map<*, *>
            ?: throw IllegalArgumentException("$label must be an object")
        val out = LinkedHashMap<String, Any?>(map.size)
        for ((k, v) in map) {
            if (k != null) {
                out[k.toString()] = v
            }
        }
        return out
    }

    private fun asOptionalStringMap(raw: Any?, label: String): Map<String, Any?> {
        if (raw == null) {
            return emptyMap()
        }
        return asStringMap(raw, label)
    }

    private fun asStringHeaders(raw: Any?): Map<String, String> {
        if (raw == null) {
            return emptyMap()
        }
        val map = raw as? Map<*, *>
            ?: throw IllegalArgumentException("notify headers must be an object")
        val out = LinkedHashMap<String, String>(map.size)
        for ((k, v) in map) {
            if (k != null && v != null) {
                out[k.toString()] = v.toString()
            }
        }
        return out
    }

    companion object {
        private const val DTS_RESOURCE_PATH = "workflow/host-dts/notify.d.ts"
        private const val MAX_BODY_PREVIEW_CHARS = 1_024
        private val VALID_LEVELS = setOf("info", "warn", "error")
    }
}
