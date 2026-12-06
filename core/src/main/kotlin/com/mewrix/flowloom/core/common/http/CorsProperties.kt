package com.mewrix.flowloom.core.common.http

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.web.cors.CorsConfiguration
import java.net.URI

/**
 * 跨站浏览器访问（如独立静态托管的 GitHub Pages 控制台）CORS 白名单配置。
 */
@ConfigurationProperties(prefix = "flowloom.cors")
data class CorsProperties(
    val allowedOriginPatterns: List<String> = DEFAULT_ALLOWED_ORIGIN_PATTERNS
) {
    companion object {
        val DEFAULT_ALLOWED_ORIGIN_PATTERNS = listOf(
            "https://*.github.io",
            "http://localhost:*",
            "http://127.0.0.1:*",
            "http://[::1]:*"
        )
    }

    fun normalizedOriginPatterns(): List<String> =
        allowedOriginPatterns
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()

    fun buildCorsConfiguration(instanceUrl: String? = null): CorsConfiguration {
        val patterns = buildSet {
            addAll(normalizedOriginPatterns())
            extractOrigin(instanceUrl)?.let(::add)
        }.toList()

        return CorsConfiguration().apply {
            allowedOriginPatterns = patterns
            allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            allowedHeaders = listOf("*")
            exposedHeaders = listOf("ETag", "Cache-Control", "Content-Type")
            allowCredentials = true
            maxAge = 3600L
        }
    }

    private fun extractOrigin(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val uri = runCatching { URI.create(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        val portSuffix = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://$host$portSuffix"
    }
}
