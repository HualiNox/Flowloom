package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.common.Result
import java.net.URI
import java.net.URISyntaxException

/**
 * 实例 URL 校验与规范化工具。
 *
 * 仅允许无凭据、无查询串与片段的 `http` / `https` 基础地址，并统一移除末尾多余斜杠、小写协议与主机名。
 */
internal object InstanceUrlSupport {
    private val ALLOWED_SCHEMES = setOf("http", "https")

    /**
     * 校验并规范化实例访问 URL。
     *
     * @param rawUrl 用户提交的原始 URL 字符串
     * @return 校验通过时返回规范化后的基础 URL；否则返回 [InstanceErrorCode.INSTANCE_INVALID_URL]
     */
    fun normalizeAndValidate(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return invalidUrl("url must not be blank")
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return invalidUrl("url must not contain whitespace or control characters")
        }

        val uri = try {
            URI(trimmed)
        } catch (_: URISyntaxException) {
            return invalidUrl("url syntax is invalid")
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme !in ALLOWED_SCHEMES) {
            return invalidUrl("url scheme must be http or https")
        }

        if (uri.rawUserInfo != null) {
            return invalidUrl("url must not contain embedded credentials")
        }

        val host = uri.host
        if (host.isNullOrBlank()) {
            return invalidUrl("url must contain a valid host")
        }

        if (uri.port != -1 && uri.port !in 1..65535) {
            return invalidUrl("url port must be between 1 and 65535")
        }

        if (uri.rawQuery != null || uri.rawFragment != null) {
            return invalidUrl("url must not contain query parameters or fragments")
        }

        val normalizedPath = (uri.rawPath ?: "").trimEnd('/')
        if (normalizedPath.endsWith("/api/v1/instance/ping", ignoreCase = true) ||
            normalizedPath.endsWith("/api/v1", ignoreCase = true) ||
            normalizedPath.endsWith("/api", ignoreCase = true)
        ) {
            return invalidUrl("url should be the instance base URL without the /api suffix")
        }

        val normalizedUri = try {
            URI(
                scheme,
                null,
                host.lowercase(),
                uri.port,
                normalizedPath.ifEmpty { null },
                null,
                null
            )
        } catch (_: URISyntaxException) {
            return invalidUrl("url could not be normalized")
        }

        return Result.success(normalizedUri.toASCIIString())
    }

    /**
     * 构造格式校验失败结果。
     *
     * @param reason 具体原因
     * @return 携带 [InstanceErrorCode.INSTANCE_INVALID_URL] 的错误结果
     */
    private fun invalidUrl(reason: String): Result<String> =
        Result.error(InstanceErrorCode.INSTANCE_INVALID_URL, reason)
}
