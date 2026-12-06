package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.auth.PublicEndpoint
import com.mewrix.flowloom.core.bootstrap.BootstrapErrorCode
import com.mewrix.flowloom.core.bootstrap.BootstrapPhase
import com.mewrix.flowloom.core.bootstrap.BootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.request.InstanceConfigRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.InstancePingResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 实例基础信息与自检探测控制器。
 *
 * - `GET /api/v1/instance/ping`：公开探针，供外部 URL 可达性验证使用；
 * - `GET /api/v1/instance` 与 `PUT /api/v1/instance`：读取或更新实例配置（受登录拦截器保护）。
 *
 * @param instanceService 实例信息服务
 * @param instanceProbeService 实例 URL 后端可达性探测服务
 * @param bootstrapService 引导状态服务，用于在更新实例配置后同步刷新状态快照
 * @param apiResponseFactory 统一响应包装工厂
 */
@RestController
@RequestMapping("/api/v1/instance")
class InstanceController(
    private val instanceService: InstanceService,
    private val instanceProbeService: InstanceProbeService,
    private val bootstrapService: BootstrapService,
    private val apiResponseFactory: ApiResponseFactory
) {
    /**
     * 获取当前已保存的实例基础配置（包含 `instanceId` 与对外 `url`）。
     *
     * @return [InstanceConfig]
     */
    @GetMapping
    fun getInstanceConfig(): ApiResponse<InstanceConfig> =
        apiResponseFactory.success(instanceService.snapshot())

    /**
     * 在升级补齐或已初始化阶段更新实例对外访问 URL。
     * 会先校验格式并执行后端可达性探测，通过后落盘并刷新引导状态快照（若正处于 `UPGRADING` 且其余步骤已完成则自动转为 `INITIALIZED`）。
     *
     * @param body 实例访问 URL 请求
     * @return 更新后的 [InstanceConfig]；阶段不允许、格式错误或探测失败时返回对应错误响应
     */
    @PutMapping
    fun updateInstanceUrl(
        @RequestBody body: InstanceConfigRequest
    ): ResponseEntity<ApiResponse<InstanceConfig>> {
        when (bootstrapService.snapshot().phase) {
            BootstrapPhase.EDITING -> return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(apiResponseFactory.error(BootstrapErrorCode.INSTANCE_NOT_INITIALIZED))

            BootstrapPhase.CONFIRMING -> return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(apiResponseFactory.error(BootstrapErrorCode.BOOTSTRAP_CONFIRMING))

            BootstrapPhase.UPGRADING,
            BootstrapPhase.INITIALIZED -> Unit
        }

        val validated = InstanceUrlSupport.normalizeAndValidate(body.url)
        if (validated.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(apiResponseFactory.error(validated.errorCode, *validated.args))
        }
        val normalizedUrl = checkNotNull(validated.data)

        val probe = instanceProbeService.probe(normalizedUrl)
        if (!probe.reachable) {
            val errorCode = probe.errorCode ?: InstanceErrorCode.INSTANCE_URL_UNREACHABLE
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(apiResponseFactory.error(errorCode, probe.detail ?: ""))
        }

        instanceService.persistUrl(normalizedUrl)
        bootstrapService.refreshSnapshot()
        return ResponseEntity.ok(apiResponseFactory.success(instanceService.snapshot()))
    }

    /**
     * 返回当前实例的唯一标识并原样回显合法的随机挑战令牌，禁止中间代理缓存。
     *
     * @param challenge 可选的随机挑战串（仅限非控制字符且长度不超过 128）
     * @return 包含实例标识与挑战串的标准响应
     */
    @PublicEndpoint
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
