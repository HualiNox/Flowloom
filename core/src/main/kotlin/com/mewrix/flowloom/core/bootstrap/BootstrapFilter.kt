package com.mewrix.flowloom.core.bootstrap

import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.ErrorCode
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper

/**
 * 根据内存中的引导阶段限制接口访问：
 * 引导或升级补齐未完成时只开放引导接口，全部完成后引导接口锁定、其余接口放行。
 *
 * 这里只做阶段级的拦截，不处理并发下的阶段变化（例如正在确认），
 * 那部分由 [BootstrapService] 在锁内再次检查。
 */
@Component
class BootstrapFilter(
    private val bootstrapService: BootstrapService,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : OncePerRequestFilter() {
    companion object {
        /**
         * 与引导阶段无关、任何阶段都放行的接口。状态查询、配置测试、实例 URL 更新和退出仍要求管理员会话（由 AuthFilter 校验），
         * 实例连通探针 `/api/v1/instance/ping` 允许无会话探测。
         */
        private val UNFILTERED_ENDPOINTS: Set<String> = setOf(
            "${HttpMethod.GET.name()} /api/v1/bootstrap/status",
            "${HttpMethod.POST.name()} /api/v1/bootstrap/database/test",
            "${HttpMethod.POST.name()} /api/v1/bootstrap/instance/test",
            "${HttpMethod.PUT.name()} /api/v1/instance",
            "${HttpMethod.GET.name()} /api/v1/instance/ping",
            "${HttpMethod.POST.name()} /api/v1/auth/login",
            "${HttpMethod.POST.name()} /api/v1/auth/logout"
        )

        /** 仅在引导或升级未完成时开放的配置接口，完成后访问会返回 INSTANCE_ALREADY_INITIALIZED。 */
        private val BOOTSTRAP_ENDPOINTS = setOf(
            "${HttpMethod.GET.name()} /api/v1/bootstrap/databases",
            "${HttpMethod.PUT.name()} /api/v1/bootstrap/database",
            "${HttpMethod.PUT.name()} /api/v1/bootstrap/instance",
            "${HttpMethod.POST.name()} /api/v1/bootstrap/confirm"
        )
    }

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        val path = request.requestURI.removePrefix(request.contextPath)
        return "${request.method} $path" in UNFILTERED_ENDPOINTS
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain
    ) {
        val path = request.requestURI.removePrefix(request.contextPath)
        val endpoint = "${request.method} $path"
        if (bootstrapService.isInitialized()) {
            if (endpoint in BOOTSTRAP_ENDPOINTS) {
                writeForbidden(response, BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                return
            }
        } else {
            if (endpoint !in BOOTSTRAP_ENDPOINTS) {
                writeForbidden(response, BootstrapErrorCode.INSTANCE_NOT_INITIALIZED)
                return
            }
        }

        filterChain.doFilter(request, response)
    }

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
