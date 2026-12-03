package com.mewrix.flowloom.core.bootstrap

import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.ErrorCode
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper

/**
 * 根据内存中的引导阶段限制接口访问：
 * - 未完成引导时：仅放行 `/api/v1/bootstrap/...` 引导接口、登录/登出接口及实例连通探针，其余请求返回 `INSTANCE_NOT_INITIALIZED`；
 * - 已完成引导时：拦截 `GET /api/v1/bootstrap/status` 以外的 `/api/v1/bootstrap/...` 引导接口并返回 `INSTANCE_ALREADY_INITIALIZED`，其余接口放行。
 *
 * 这里只做阶段级的拦截，不处理并发下的阶段变化（例如正在确认），
 * 那部分由 [BootstrapService] 在锁内再次检查。
 */
@Component
@Order(10)
class BootstrapFilter(
    private val bootstrapService: BootstrapService,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : OncePerRequestFilter() {
    companion object {
        private const val BOOTSTRAP_PATH_PREFIX = "/api/v1/bootstrap"
        private val BOOTSTRAP_STATUS_ENDPOINT = "${HttpMethod.GET.name()} /api/v1/bootstrap/status"

        /**
         * 引导阶段额外放行的非引导接口：
         * 登录/登出用于管理员会话鉴权，实例探针 `/api/v1/instance/ping` 用于引导期实例 URL 可达性自检。
         */
        private val BOOTSTRAP_ALLOWED_ENDPOINTS: Set<String> = setOf(
            "${HttpMethod.POST.name()} /api/v1/auth/login",
            "${HttpMethod.POST.name()} /api/v1/auth/logout",
            "${HttpMethod.GET.name()} /api/v1/instance/ping"
        )
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val path = request.requestURI.removePrefix(request.contextPath)
        val endpoint = "${request.method} $path"
        val isBootstrapPath = isBootstrapPath(path)

        // Status 用于实例状态判断，直接放行，避免在引导阶段被拦截
        // 导致状态判断失败
        if (endpoint == BOOTSTRAP_STATUS_ENDPOINT) {
            filterChain.doFilter(request, response)
            return
        }

        if (bootstrapService.isInitialized()) {
            if (isBootstrapPath) {
                writeForbidden(response, BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                return
            }
        } else {
            if (!isBootstrapPath && endpoint !in BOOTSTRAP_ALLOWED_ENDPOINTS) {
                writeForbidden(response, BootstrapErrorCode.INSTANCE_NOT_INITIALIZED)
                return
            }
        }

        filterChain.doFilter(request, response)
    }

    private fun isBootstrapPath(path: String): Boolean =
        path == BOOTSTRAP_PATH_PREFIX || path.startsWith("$BOOTSTRAP_PATH_PREFIX/")

    /** 在过滤器中直接写入带国际化错误消息的标准 API 响应。 */
    private fun writeForbidden(response: HttpServletResponse, errorCode: ErrorCode) {
        response.status = HttpStatus.FORBIDDEN.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        objectMapper.writeValue(
            response.writer,
            apiResponseFactory.error<Unit>(errorCode)
        )
    }
}
