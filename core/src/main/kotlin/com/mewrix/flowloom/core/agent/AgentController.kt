package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.dto.response.AddAgentRegistrationResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Agent 注册与管理接口控制器。
 *
 * @param agentService Agent 注册与管理服务
 * @param apiResponseFactory 统一响应包装工厂
 */
@RestController
@RequestMapping("/api/v1/agent")
class AgentController(
    private val agentService: AgentService,
    private val apiResponseFactory: ApiResponseFactory
) {
    /**
     * 创建新的 Agent 临时注册 token，并返回该 token 与当前实例记录的对外 URL。
     * 失败时不返回内部错误详情，避免暴露敏感信息。
     *
     * @return 成功时返回包含 `token` 与 `url` 的标准响应；失败时返回空响应体
     */
    @PostMapping("/add")
    fun add(): ResponseEntity<ApiResponse<AddAgentRegistrationResponse>> {
        val response = agentService.createRegistration()
            ?: return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build()

        return ResponseEntity.ok(apiResponseFactory.success(response))
    }
}
