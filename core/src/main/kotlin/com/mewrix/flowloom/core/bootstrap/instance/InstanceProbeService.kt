package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.bootstrap.dto.response.InstancePingResponse
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonTypeRef
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.security.SecureRandom
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * 探测结果模型。
 *
 * @property reachable URL 是否对后端可达且命中当前实例
 * @property normalizedUrl 已规范化的基础 URL
 * @property latencyMs 本次探测往返耗时（毫秒）
 * @property errorCode 失败时的业务错误码，成功时为 null
 * @property detail 失败时的单行诊断信息，成功时为 null
 */
data class InstanceUrlProbeResult(
    val reachable: Boolean,
    val normalizedUrl: String,
    val latencyMs: Long,
    val errorCode: InstanceErrorCode? = null,
    val detail: String? = null
)

/**
 * 实例 URL 后端可达性探测服务。
 *
 * 由后端主动向 `<normalizedUrl>/api/v1/instance/ping` 发起带随机 `challenge` 的 HTTP 请求，
 * 验证 DNS/TCP/TLS 连通性、反向代理对 `/api/` 的路由转发是否正确，以及响应 `instanceId`
 * 与当前运行实例一致（避免误命中静态首页 200 HTML 或其他实例）。
 *
 * @param instanceService 实例信息服务，提供当前实例的 [InstanceConfig.instanceId]
 * @param objectMapper Jackson 映射器，用于解析探针响应体
 */
@Service
class InstanceProbeService(
    private val instanceService: InstanceService,
    private val objectMapper: ObjectMapper
) {
    companion object {
        private const val PING_PATH = "/api/v1/instance/ping"
        private const val CHALLENGE_BYTES = 16
        private const val MAX_RESPONSE_BYTES = 16 * 1024
        private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
        private val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(5)
        private val PING_RESPONSE_TYPE = jacksonTypeRef<ApiResponse<InstancePingResponse>>()
    }

    private val log = LoggerFactory.getLogger(InstanceProbeService::class.java)
    private val secureRandom = SecureRandom()
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(CONNECT_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    /**
     * 向已规范化的实例 URL 发起自检探测。
     *
     * @param normalizedUrl 已通过 [InstanceUrlSupport.normalizeAndValidate] 的基础 URL
     * @return 探测结果 [InstanceUrlProbeResult]
     */
    fun probe(normalizedUrl: String): InstanceUrlProbeResult {
        val challenge = generateChallenge()
        val targetUri = URI.create("$normalizedUrl$PING_PATH?challenge=$challenge")
        val request = HttpRequest.newBuilder(targetUri)
            .timeout(REQUEST_TIMEOUT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "Flowloom-Core-Probe/1.0")
            .GET()
            .build()

        val startNanos = System.nanoTime()
        val response = try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
        } catch (ex: HttpTimeoutException) {
            return failure(
                normalizedUrl,
                startNanos,
                InstanceErrorCode.INSTANCE_URL_UNREACHABLE,
                "Connection or read timed out"
            )
        } catch (ex: SSLException) {
            return failure(normalizedUrl, startNanos, InstanceErrorCode.INSTANCE_URL_TLS_FAILED, sanitizeMessage(ex))
        } catch (ex: IOException) {
            val sslCause = findCause<SSLException>(ex)
            val code =
                if (sslCause != null) InstanceErrorCode.INSTANCE_URL_TLS_FAILED else InstanceErrorCode.INSTANCE_URL_UNREACHABLE
            val detail = sanitizeMessage(sslCause ?: ex)
            log.debug("Instance URL probe failed for {}: {}", normalizedUrl, detail)
            return failure(normalizedUrl, startNanos, code, detail)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return failure(normalizedUrl, startNanos, InstanceErrorCode.INSTANCE_URL_UNREACHABLE, "Probe interrupted")
        }

        val latencyMs = elapsedMillis(startNanos)
        val bodyBytes = try {
            response.body().use { readBoundedBytes(it) }
        } catch (ex: IOException) {
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_UNREACHABLE,
                detail = sanitizeMessage(ex)
            )
        }

        val status = response.statusCode()
        if (status in 300..399) {
            val location = response.headers().firstValue("Location").orElse(null)
            val targetHint = location?.let { " -> $it" } ?: ""
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_UNREACHABLE,
                detail = "HTTP $status redirect$targetHint; please configure the direct canonical URL"
            )
        }

        if (status != 200) {
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_UNREACHABLE,
                detail = "HTTP $status returned by $PING_PATH"
            )
        }

        val parsed = try {
            objectMapper.readValue(bodyBytes, PING_RESPONSE_TYPE)
        } catch (_: JacksonException) {
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_MISMATCH,
                detail = "Endpoint $PING_PATH did not return a valid Flowloom JSON response (check reverse proxy /api/ forwarding)"
            )
        }

        val expectedInstanceId = instanceService.snapshot().instanceId
        val data = parsed.data
        if (parsed.code != CommonErrorCode.OK.getCode() || data == null) {
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_MISMATCH,
                detail = "Unexpected response code '${parsed.code}' from $PING_PATH"
            )
        }

        if (data.instanceId != expectedInstanceId) {
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_MISMATCH,
                detail = "Reached a different Flowloom instance (${data.instanceId} != $expectedInstanceId)"
            )
        }

        if (data.challenge != challenge) {
            return InstanceUrlProbeResult(
                reachable = false,
                normalizedUrl = normalizedUrl,
                latencyMs = latencyMs,
                errorCode = InstanceErrorCode.INSTANCE_URL_MISMATCH,
                detail = "Ping challenge mismatch or cached response detected at $PING_PATH"
            )
        }

        return InstanceUrlProbeResult(
            reachable = true,
            normalizedUrl = normalizedUrl,
            latencyMs = latencyMs
        )
    }

    /**
     * 生成单次探测使用的随机 challenge 字符串。
     *
     * @return URL 安全的 Base64 编码挑战串
     */
    private fun generateChallenge(): String {
        val bytes = ByteArray(CHALLENGE_BYTES)
        secureRandom.nextBytes(bytes)
        return EncodingSupport.encodeBase64Url(bytes)
    }

    /**
     * 限制读取响应体最大字节数，避免目标 URL 返回超大内容导致内存占用过高。
     *
     * @param input HTTP 响应输入流
     * @return 读取到的字节数组（最多 [MAX_RESPONSE_BYTES] 字节）
     * @throws IOException 读取失败时抛出
     */
    private fun readBoundedBytes(input: InputStream): ByteArray {
        val buffer = ByteArray(MAX_RESPONSE_BYTES)
        var total = 0
        while (total < MAX_RESPONSE_BYTES) {
            val read = input.read(buffer, total, MAX_RESPONSE_BYTES - total)
            if (read <= 0) break
            total += read
        }
        return buffer.copyOf(total)
    }

    /**
     * 构造探测失败结果。
     */
    private fun failure(
        normalizedUrl: String,
        startNanos: Long,
        code: InstanceErrorCode,
        detail: String
    ): InstanceUrlProbeResult =
        InstanceUrlProbeResult(
            reachable = false,
            normalizedUrl = normalizedUrl,
            latencyMs = elapsedMillis(startNanos),
            errorCode = code,
            detail = detail
        )

    private fun elapsedMillis(startNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos).coerceAtLeast(0L)

    private fun sanitizeMessage(ex: Throwable): String =
        ex.message?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: ex.javaClass.simpleName

    private inline fun <reified T : Throwable> findCause(ex: Throwable): T? {
        var current: Throwable? = ex
        while (current != null) {
            if (current is T) return current
            current = current.cause
        }
        return null
    }
}
