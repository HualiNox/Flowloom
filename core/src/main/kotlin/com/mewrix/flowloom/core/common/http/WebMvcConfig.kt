package com.mewrix.flowloom.core.common.http

import com.mewrix.flowloom.core.auth.AuthInterceptor
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * Spring MVC 路由拦截器显式挂载配置。
 *
 * - 管理员控制台接口（`/api/v1/agents/...`、`/api/v1/auth/...`、`/api/v1/bootstrap/...`、`/api/v1/instance/...`）
 *   统一挂载 [AuthInterceptor]，配合 [com.mewrix.flowloom.core.auth.PublicEndpoint] 声明式放行公开接口；
 * - Agent 设备协议组（`/api/v1/agent/...`）整组排除管理员会话鉴权。
 */
@Configuration
class WebMvcConfig(
    private val authInterceptor: AuthInterceptor
) : WebMvcConfigurer {

    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(authInterceptor)
            .addPathPatterns("/api/v1/**")
            .excludePathPatterns("/api/v1/agent/**")
    }
}
