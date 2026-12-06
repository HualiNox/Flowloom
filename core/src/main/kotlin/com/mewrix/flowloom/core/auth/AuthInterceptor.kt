package com.mewrix.flowloom.core.auth

import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.HandlerInterceptor
import tools.jackson.databind.ObjectMapper

/**
 * 管理员会话鉴权拦截器（由 [com.mewrix.flowloom.core.common.http.WebMvcConfig] 显式挂载）。
 *
 * - 未标注 [PublicEndpoint] 的控制器/接口默认校验管理员会话（`Authorization: Bearer` 或会话 Cookie），未登录返回 401；
 * - `/api/v1/agent/...` 路由组在 MVC 拦截器配置中整组排除，由 Agent 签名过滤器或 WS 握手拦截器独立鉴权。
 */
@Component
class AuthInterceptor(
    private val sessionService: SessionService,
    private val sessionCookieManager: SessionCookieManager,
    private val apiResponseFactory: ApiResponseFactory,
    private val objectMapper: ObjectMapper
) : HandlerInterceptor {

    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any
    ): Boolean {
        if (handler is HandlerMethod && isPublicEndpoint(handler)) {
            return true
        }

        val authenticated = sessionCookieManager.resolveToken(request)
            ?.let(sessionService::validateSession)
            ?: false

        if (!authenticated) {
            writeUnauthorized(response)
            return false
        }

        return true
    }

    private fun isPublicEndpoint(handler: HandlerMethod): Boolean =
        handler.hasMethodAnnotation(PublicEndpoint::class.java) ||
                handler.beanType.isAnnotationPresent(PublicEndpoint::class.java)

    private fun writeUnauthorized(response: HttpServletResponse) {
        response.status = HttpStatus.UNAUTHORIZED.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        objectMapper.writeValue(
            response.writer,
            apiResponseFactory.error<Any>(AuthErrorCode.UNAUTHORIZED)
        )
    }
}
