package com.mewrix.flowloom.core.agent.ws

import com.mewrix.flowloom.core.agent.terminal.AdminTerminalWsHandler
import com.mewrix.flowloom.core.agent.terminal.AdminTerminalWsHandshakeInterceptor
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.ServletWebSocketHandlerRegistry
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean

/**
 * 注册 Agent 加密 WebSocket 主连接端点（`/api/v1/agent/ws`）
 * 与管理员远程登录终端中继端点（`/api/v1/agents/{agentId}/terminal/ws`）。
 *
 * 将 WebSocket 路由优先级置于 `RequestMappingHandlerMapping`（默认 `order = 0`）之前。
 */
@Configuration
@EnableWebSocket
class AgentWsConfig(
    private val agentWsHandler: AgentWsHandler,
    private val agentWsHandshakeInterceptor: AgentWsHandshakeInterceptor,
    private val adminTerminalWsHandler: AdminTerminalWsHandler,
    private val adminTerminalWsHandshakeInterceptor: AdminTerminalWsHandshakeInterceptor
) : WebSocketConfigurer {

    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        if (registry is ServletWebSocketHandlerRegistry) {
            registry.order = Ordered.HIGHEST_PRECEDENCE
        }
        registry.addHandler(agentWsHandler, "/api/v1/agent/ws")
            .addInterceptors(agentWsHandshakeInterceptor)
            .setAllowedOrigins("*")
        registry.addHandler(adminTerminalWsHandler, "/api/v1/agents/{agentId}/terminal/ws")
            .addInterceptors(adminTerminalWsHandshakeInterceptor)
            .setAllowedOrigins("*")
    }

    @Bean
    fun createWebSocketContainer(): ServletServerContainerFactoryBean {
        return ServletServerContainerFactoryBean().apply {
            setMaxTextMessageBufferSize(1024 * 1024)
            setMaxBinaryMessageBufferSize(1024 * 1024)
        }
    }
}
