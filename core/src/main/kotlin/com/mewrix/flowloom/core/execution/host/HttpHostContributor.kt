package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.execution.ExecutionContext
import com.mewrix.flowloom.core.execution.ExecutionHostContributor
import com.mewrix.flowloom.core.script.HostFunction
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component

/**
 * 向工作流脚本注入全局 `http` 宿主能力（支持 GET/POST/PUT/PATCH/DELETE/request），
 * 并自动提供对应的 `.d.ts` 类型声明。
 */
@Component
class HttpHostContributor(
    private val hostProperties: WorkflowHostProperties,
    private val httpClient: WorkflowHttpClient
) : ExecutionHostContributor {

    override val order: Int = 10

    private val dtsContent: String by lazy {
        ClassPathResource(DTS_RESOURCE_PATH)
            .inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    override fun contributeBindings(context: ExecutionContext): Map<String, Any?> {
        if (!hostProperties.http.enabled) {
            return emptyMap()
        }
        val httpApi = linkedMapOf<String, Any?>(
            "request" to HostFunction { args ->
                val options = asStringMap(args.getOrNull(0), "http.request options")
                val url = options["url"]?.toString()
                    ?: throw IllegalArgumentException("http.request(options) requires options.url")
                val method = options["method"]?.toString() ?: "GET"
                callHttp(context, method, url, options["body"], options)
            },
            "get" to HostFunction { args ->
                val url = requireUrl(args.getOrNull(0), "http.get")
                val options = asOptionalStringMap(args.getOrNull(1), "http.get options")
                callHttp(context, "GET", url, null, options)
            },
            "post" to HostFunction { args ->
                val url = requireUrl(args.getOrNull(0), "http.post")
                val body = args.getOrNull(1)
                val options = asOptionalStringMap(args.getOrNull(2), "http.post options")
                callHttp(context, "POST", url, body, options)
            },
            "put" to HostFunction { args ->
                val url = requireUrl(args.getOrNull(0), "http.put")
                val body = args.getOrNull(1)
                val options = asOptionalStringMap(args.getOrNull(2), "http.put options")
                callHttp(context, "PUT", url, body, options)
            },
            "patch" to HostFunction { args ->
                val url = requireUrl(args.getOrNull(0), "http.patch")
                val body = args.getOrNull(1)
                val options = asOptionalStringMap(args.getOrNull(2), "http.patch options")
                callHttp(context, "PATCH", url, body, options)
            },
            "delete" to HostFunction { args ->
                val url = requireUrl(args.getOrNull(0), "http.delete")
                val options = asOptionalStringMap(args.getOrNull(1), "http.delete options")
                callHttp(context, "DELETE", url, options["body"], options)
            }
        )
        return mapOf("http" to httpApi)
    }

    override fun contributeTypeDeclarations(): String? =
        if (hostProperties.http.enabled) dtsContent else null

    private fun callHttp(
        context: ExecutionContext,
        method: String,
        url: String,
        body: Any?,
        options: Map<String, Any?>
    ): Map<String, Any?> {
        val query = asOptionalStringMap(options["query"], "http query")
        val headers = asStringHeaders(options["headers"])
        val timeoutMs = (options["timeoutMs"] as? Number)?.toLong()
        val followRedirects = options["followRedirects"] as? Boolean ?: true
        return httpClient.execute(
            context = context,
            method = method,
            rawUrl = url,
            query = query,
            headers = headers,
            body = body,
            timeoutMs = timeoutMs,
            followRedirects = followRedirects
        ).toScriptMap()
    }

    private fun requireUrl(raw: Any?, label: String): String {
        val url = raw?.toString()?.trim()
        if (url.isNullOrEmpty()) {
            throw IllegalArgumentException("$label(url, ...) requires a non-empty url")
        }
        return url
    }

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
            ?: throw IllegalArgumentException("http headers must be an object")
        val out = LinkedHashMap<String, String>(map.size)
        for ((k, v) in map) {
            if (k != null && v != null) {
                out[k.toString()] = v.toString()
            }
        }
        return out
    }

    companion object {
        private const val DTS_RESOURCE_PATH = "workflow/host-dts/http.d.ts"
    }
}
