package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.bootstrap.dto.response.InstancePingResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 实例基础探测控制器，供引导阶段或运维探针验证外部 URL 是否正确路由到当前后端实例。
 *
 * @param instanceService 实例信息服务
 * @param apiResponseFactory 统一响应包装工厂
 */
@RestController
@RequestMapping("/api/v1/instance")
class InstanceController(
    private val instanceService: InstanceService,
    private val apiResponseFactory: ApiResponseFactory
) {
    /**
     * 返回当前实例的唯一标识并原样回显合法的随机挑战令牌，禁止中间代理缓存。
     *
     * @param challenge 可选的随机挑战串（仅限非控制字符且长度不超过 128）
     * @return 包含实例标识与挑战串的标准响应
     */
    @GetMapping("/ping")
    fun ping(
        @RequestParam(required = false) challenge: String?
    ): ResponseEntity<ApiResponse<InstancePingResponse>> {
        val safeChallenge = challenge
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 128 && it.none(Char::isISOControl) }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(
                apiResponseFactory.success(
                    InstancePingResponse(
                        instanceId = instanceService.snapshot().instanceId,
                        challenge = safeChallenge
                    )
                )
            )
    }
}
