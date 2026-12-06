package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.dto.request.SetDefaultAgentRequest
import com.mewrix.flowloom.core.agent.dto.response.AddAgentRegistrationResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentListResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatusResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentResponse
import com.mewrix.flowloom.core.agent.dto.response.DefaultAgentResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 控制台管理员侧 Agent 注册凭证与设备管理接口控制器（全部受管理员会话拦截器与引导门禁保护）。
 */
@RestController
@RequestMapping("/api/v1/agents")
class AgentAdminController(
    private val agentService: AgentService,
    private val apiResponseFactory: ApiResponseFactory
) {

    /**
     * 创建新的 Agent 临时注册 token，并返回该 token 与当前实例记录的对外 URL。
     */
    @PostMapping("/registrations")
    fun createRegistration(): ApiResponse<AddAgentRegistrationResponse> =
        apiResponseFactory.success(agentService.createRegistration())

    /**
     * 查询临时注册 token 状态，供前端轮询使用，禁止缓存。
     */
    @GetMapping("/registrations/{token}/status")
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

    /**
     * 查询所有已注册的 Agent 列表（禁止缓存）。
     */
    @GetMapping
    fun listAgents(): ResponseEntity<ApiResponse<AgentListResponse>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(agentService.listAgents()))

    /**
     * 查询当前配置的默认执行 Agent（禁止缓存）。
     */
    @GetMapping("/default")
    fun getDefaultAgent(): ResponseEntity<ApiResponse<DefaultAgentResponse>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(agentService.getDefaultAgent()))

    /**
     * 设置或清除默认执行 Agent（请求体 `agentId` 为 null/空白时清除默认设置）。
     */
    @PutMapping("/default")
    fun setDefaultAgent(
        @RequestBody(required = false) request: SetDefaultAgentRequest?
    ): ResponseEntity<ApiResponse<DefaultAgentResponse>> {
        val result = agentService.setDefaultAgent(request?.agentId)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 将指定路径参数对应的已注册 Agent 设为默认执行 Agent。
     */
    @PutMapping("/{agentId}/default")
    fun setDefaultAgentByPath(
        @PathVariable agentId: String
    ): ResponseEntity<ApiResponse<DefaultAgentResponse>> {
        val result = agentService.setDefaultAgent(agentId)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 清除当前默认执行 Agent 设置。
     */
    @DeleteMapping("/default")
    fun clearDefaultAgent(): ResponseEntity<ApiResponse<Unit>> {
        val result = agentService.clearDefaultAgent()
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 按唯一标识查询单个已注册 Agent 详情（禁止缓存）。
     */
    @GetMapping("/{agentId}")
    fun getAgent(
        @PathVariable agentId: String
    ): ResponseEntity<ApiResponse<AgentResponse>> {
        val result = agentService.getAgent(agentId)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 删除指定已注册 Agent 并关闭其活跃 WS 会话。
     */
    @DeleteMapping("/{agentId}")
    fun deleteAgent(
        @PathVariable agentId: String
    ): ResponseEntity<ApiResponse<Unit>> {
        val result = agentService.deleteAgent(agentId)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(errorStatusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    private fun errorStatusOf(errorCode: ErrorCode): HttpStatus =
        when (errorCode) {
            AgentErrorCode.AGENT_NOT_FOUND,
            AgentErrorCode.DEFAULT_AGENT_NOT_CONFIGURED -> HttpStatus.NOT_FOUND

            else -> HttpStatus.BAD_REQUEST
        }
}
