package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.execution.ExecutionContext
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * 工作流沙箱受控 HTTP 客户端：
 * - 强制限制仅允许 http/https 协议，并在每次发起请求及每次重定向前执行 DNS 解析与私网/回环地址拦截（SSRF 防护）；
 * - 支持可选域名白名单、超时上限、流式响应体积截断保护与 JSON 自动反序列化。
 */
@Service
class WorkflowHttpClient(
    private val hostProperties: WorkflowHostProperties,
    private val objectMapper: ObjectMapper
) {
    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    data class HttpCallResult(
        val ok: Boolean,
        val status: Int,
        val url: String,
        val headers: Map<String, String>,
        val text: String,
        val json: Any?,
        val durationMs: Long
    ) {
        fun toScriptMap(): Map<String, Any?> = linkedMapOf(
            "ok" to ok,
            "status" to status,
            "url" to url,
            "headers" to headers,
            "text" to text,
            "json" to json,
            "durationMs" to durationMs
        )
    }

    fun execute(
        context: ExecutionContext,
        method: String,
        rawUrl: String,
        query: Map<String, Any?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        body: Any? = null,
        timeoutMs: Long? = null,
        followRedirects: Boolean = true
    ): HttpCallResult {
        val cfg = hostProperties.http
        val normalizedMethod = method.trim().uppercase()
        require(normalizedMethod in ALLOWED_METHODS) {
            "Unsupported HTTP method: $method"
        }

        val effectiveTimeoutMs = (timeoutMs ?: cfg.defaultTimeoutMs)
            .coerceIn(100L, cfg.maxTimeoutMs.coerceAtLeast(100L))

        val initialUri = appendQuery(parseAndValidateUri(rawUrl, cfg), query)
        val (bodyText, defaultContentType) = encodeBody(body)

        val startNanos = System.nanoTime()
        var currentUri = initialUri
        var currentMethod = normalizedMethod
        var currentBodyText = bodyText
        var redirects = 0

        while (true) {
            if (context.isCancelled()) {
                throw InterruptedException("Execution cancelled before HTTP request")
            }
            validateUriPolicy(currentUri, cfg)

            val builder = HttpRequest.newBuilder(currentUri)
                .timeout(Duration.ofMillis(effectiveTimeoutMs))

            var hasUserAgent = false
            var hasContentType = false
            for ((k, v) in headers) {
                val key = k.trim()
                if (key.isEmpty() || key.equals("host", ignoreCase = true) ||
                    key.equals("content-length", ignoreCase = true) ||
                    key.equals("connection", ignoreCase = true)
                ) {
                    continue
                }
                if (key.equals("user-agent", ignoreCase = true)) {
                    hasUserAgent = true
                }
                if (key.equals("content-type", ignoreCase = true)) {
                    hasContentType = true
                }
                builder.header(key, v)
            }
            if (!hasUserAgent && cfg.userAgent.isNotBlank()) {
                builder.header("User-Agent", cfg.userAgent)
            }
            if (!hasContentType && defaultContentType != null && currentBodyText != null) {
                builder.header("Content-Type", defaultContentType)
            }

            val publisher = if (currentBodyText != null && currentMethod !in BODY_LESS_METHODS) {
                HttpRequest.BodyPublishers.ofString(currentBodyText, StandardCharsets.UTF_8)
            } else {
                HttpRequest.BodyPublishers.noBody()
            }
            builder.method(currentMethod, publisher)

            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
            val status = response.statusCode()

            if (followRedirects && status in REDIRECT_STATUSES) {
                val location = response.headers().firstValue("location").orElse(null)
                runCatching { response.body().close() }
                if (location.isNullOrBlank()) {
                    val durationMs = (System.nanoTime() - startNanos) / 1_000_000L
                    return HttpCallResult(
                        ok = false,
                        status = status,
                        url = currentUri.toString(),
                        headers = flattenHeaders(response),
                        text = "",
                        json = null,
                        durationMs = durationMs
                    )
                }
                if (redirects >= cfg.maxRedirects) {
                    throw IllegalStateException("Too many HTTP redirects (max ${cfg.maxRedirects})")
                }
                redirects++
                currentUri = currentUri.resolve(location.trim())
                if (status == 303 || ((status == 301 || status == 302) && currentMethod == "POST")) {
                    currentMethod = "GET"
                    currentBodyText = null
                }
                continue
            }

            val rawBytes = response.body().use { input ->
                readBounded(input, cfg.maxResponseBytes)
            }
            val text = String(rawBytes, StandardCharsets.UTF_8)
            val flatHeaders = flattenHeaders(response)
            val contentType =
                flatHeaders.entries.firstOrNull { it.key.equals("content-type", ignoreCase = true) }?.value
            val parsedJson = tryParseJson(text, contentType)
            val durationMs = (System.nanoTime() - startNanos) / 1_000_000L

            return HttpCallResult(
                ok = status in 200..299,
                status = status,
                url = currentUri.toString(),
                headers = flatHeaders,
                text = text,
                json = parsedJson,
                durationMs = durationMs
            )
        }
    }

    private fun parseAndValidateUri(rawUrl: String, cfg: WorkflowHostProperties.HttpHostProperties): URI {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "HTTP url must not be blank" }
        val uri = try {
            URI.create(trimmed)
        } catch (ex: Exception) {
            throw IllegalArgumentException("Invalid HTTP url: $rawUrl", ex)
        }
        validateUriPolicy(uri, cfg)
        return uri
    }

    private fun validateUriPolicy(uri: URI, cfg: WorkflowHostProperties.HttpHostProperties) {
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") {
            "Only http and https schemes are allowed (got: ${uri.scheme})"
        }
        val host = uri.host?.trim()?.lowercase()
            ?: throw IllegalArgumentException("HTTP url must include a valid host")

        if (cfg.allowedDomains.isNotEmpty()) {
            val matched = cfg.allowedDomains.any { allowed ->
                val clean = allowed.trim().lowercase().removePrefix(".")
                clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
            }
            if (!matched) {
                throw SecurityException("HTTP host '$host' is not in allowedDomains whitelist")
            }
        }

        if (!cfg.allowPrivateAddresses) {
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
                throw SecurityException("HTTP access to local host '$host' is blocked by SSRF policy")
            }
            val addresses = try {
                InetAddress.getAllByName(host)
            } catch (ex: Exception) {
                throw IllegalArgumentException("Failed to resolve host '$host': ${ex.message}", ex)
            }
            for (addr in addresses) {
                if (isBlockedAddress(addr)) {
                    throw SecurityException(
                        "HTTP access to private or reserved address '${addr.hostAddress}' ($host) is blocked by SSRF policy"
                    )
                }
            }
        }
    }

    private fun isBlockedAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        return when (addr) {
            is Inet4Address -> {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                val second = b[1].toInt() and 0xFF
                // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 169.254.0.0/16 (cloud metadata), 198.18.0.0/15
                first == 0 ||
                        (first == 100 && second in 64..127) ||
                        (first == 169 && second == 254) ||
                        (first == 198 && (second == 18 || second == 19))
            }

            is Inet6Address -> {
                val b = addr.address
                val first = b[0].toInt() and 0xFF
                // fc00::/7 Unique Local Address
                (first and 0xFE) == 0xFC
            }

            else -> false
        }
    }

    private fun appendQuery(uri: URI, query: Map<String, Any?>): URI {
        if (query.isEmpty()) {
            return uri
        }
        val extra = query.entries
            .filter { it.value != null }
            .joinToString("&") { (k, v) ->
                val ek = URLEncoder.encode(k, StandardCharsets.UTF_8)
                val ev = URLEncoder.encode(v.toString(), StandardCharsets.UTF_8)
                "$ek=$ev"
            }
        if (extra.isEmpty()) {
            return uri
        }
        val combined = if (uri.rawQuery.isNullOrBlank()) extra else "${uri.rawQuery}&$extra"
        return URI(uri.scheme, uri.rawAuthority, uri.rawPath, combined, uri.rawFragment)
    }

    private fun encodeBody(body: Any?): Pair<String?, String?> {
        if (body == null) {
            return null to null
        }
        if (body is String) {
            return body to "text/plain; charset=utf-8"
        }
        val json = objectMapper.writeValueAsString(body)
        return json to "application/json; charset=utf-8"
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val limit = maxBytes.coerceAtLeast(1024)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) {
                break
            }
            if (total + read > limit) {
                throw IllegalStateException("HTTP response body exceeds maximum allowed size ($limit bytes)")
            }
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun flattenHeaders(response: HttpResponse<*>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for ((key, values) in response.headers().map()) {
            if (values.isNotEmpty()) {
                result[key.lowercase()] = values.joinToString(", ")
            }
        }
        return result
    }

    private fun tryParseJson(text: String, contentType: String?): Any? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        val looksJson = (contentType?.contains("json", ignoreCase = true) == true) ||
                trimmed.startsWith("{") ||
                trimmed.startsWith("[")
        if (!looksJson) {
            return null
        }
        return runCatching { objectMapper.readValue(trimmed, Any::class.java) }.getOrNull()
    }

    companion object {
        private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
        private val BODY_LESS_METHODS = setOf("GET", "HEAD")
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    }
}
