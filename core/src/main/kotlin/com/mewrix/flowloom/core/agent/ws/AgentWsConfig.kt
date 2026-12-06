package com.mewrix.flowloom.core.agent.ws

import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.ServletWebSocketHandlerRegistry
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry

/**
 * 注册 Agent 加密 WebSocket 主连接端点。
 *
 * 将 WebSocket 路由优先级置于 `RequestMappingHandlerMapping`（默认 `order = 0`）之前，
 * 避免 `GET /api/v1/agent/ws` 被 [com.mewrix.flowloom.core.agent.AgentController.getAgent] 的 `/{agentId}` 路径抢先匹配。
 */
@Configuration
@EnableWebSocket
class AgentWsConfig(
    private val agentWsHandler: AgentWsHandler,
    private val agentWsHandshakeInterceptor: AgentWsHandshakeInterceptor
) : WebSocketConfigurer {

    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        if (registry is ServletWebSocketHandlerRegistry) {
            registry.order = Ordered.HIGHEST_PRECEDENCE
        }
        registry.addHandler(agentWsHandler, "/api/v1/agent/ws")
            .addInterceptors(agentWsHandshakeInterceptor)
            .setAllowedOrigins("*")
    }
}
