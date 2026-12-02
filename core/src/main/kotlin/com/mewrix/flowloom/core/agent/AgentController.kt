package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.dto.response.AddAgentRegistrationResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatusResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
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
     *
     * @return 包含 `token` 与 `url` 的标准响应
     */
    @PostMapping("/add")
    fun add(): ApiResponse<AddAgentRegistrationResponse> =
        apiResponseFactory.success(agentService.createRegistration())

    /**
     * 查询临时注册 token 状态，供前端轮询使用，禁止缓存。
     * 非法或不存在的 token 返回业务错误码（不附带错误消息）。
     *
     * @param token 临时注册 token
     * @return 有效 token 返回 `status`；非法 token 返回 400 业务错误码
     */
    @GetMapping("/register/add/{token}/status")
    fun getRegistrationStatus(
        @PathVariable token: String
    ): ResponseEntity<ApiResponse<AgentRegistrationStatusResponse>> {
        val result = agentService.getRegistrationStatus(token)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest().body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }
}
