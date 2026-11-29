package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.bootstrap.BootstrapErrorCode
import com.mewrix.flowloom.core.bootstrap.BootstrapPhase
import com.mewrix.flowloom.core.bootstrap.BootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.request.InstanceConfigRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.GetStatusResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.InstanceTestResponse
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.service.I18nService
import org.springframework.stereotype.Service

/**
 * 实例配置引导业务服务，负责校验实例对外访问 URL、执行后端可达性探测，
 * 并在探测通过后保存为引导草稿（升级阶段则直接持久化并刷新状态）。
 *
 * @param bootstrapService 引导流程管理服务
 * @param instanceSetupStep 实例引导步骤定义
 * @param instanceProbeService 实例 URL 后端可达性探测服务
 * @param i18nService 国际化消息解析服务
 */
@Service
class InstanceBootstrapService(
    private val bootstrapService: BootstrapService,
    private val instanceSetupStep: InstanceSetupStep,
    private val instanceProbeService: InstanceProbeService,
    private val i18nService: I18nService
) {
    /**
     * 校验实例 URL 格式并测试其对当前后端的可达性。
     * 格式非法时返回错误码；格式合法时返回探测明细结果。
     *
     * @param request 实例 URL 配置请求
     * @return 探测结果封装；格式校验失败时携带 [InstanceErrorCode.INSTANCE_INVALID_URL]
     */
    fun testUrl(request: InstanceConfigRequest): Result<InstanceTestResponse> {
        val validated = InstanceUrlSupport.normalizeAndValidate(request.url)
        if (validated.errorCode != CommonErrorCode.OK) {
            return Result.error(validated.errorCode, *validated.args)
        }
        val normalizedUrl = checkNotNull(validated.data)
        val probe = instanceProbeService.probe(normalizedUrl)

        val localizedMessage = probe.errorCode?.let { code ->
            i18nService.getMessage(code, probe.detail ?: "")
        }

        return Result.success(
            InstanceTestResponse(
                reachable = probe.reachable,
                normalizedUrl = probe.normalizedUrl,
                latencyMs = probe.latencyMs,
                errorCode = probe.errorCode,
                message = localizedMessage,
                detail = probe.detail
            )
        )
    }

    /**
     * 校验实例 URL 格式并执行后端可达性预检，通过后保存为引导草稿（升级阶段缺失时直接持久化并推进状态）。
     * 网络探测在 [BootstrapService] 锁外执行，避免阻塞引导状态快照读取。
     *
     * @param request 实例 URL 配置请求
     * @return 成功时返回最新引导状态快照；格式错误、不可达或阶段冲突时返回对应错误码
     */
    fun saveDraft(request: InstanceConfigRequest): Result<GetStatusResponse> {
        when (bootstrapService.snapshot().phase) {
            BootstrapPhase.INITIALIZED -> return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
            BootstrapPhase.CONFIRMING -> return Result.error(BootstrapErrorCode.BOOTSTRAP_CONFIRMING)
            BootstrapPhase.UPGRADING -> {
                if (instanceSetupStep.isConfigured()) {
                    return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                }
            }

            BootstrapPhase.EDITING -> Unit
        }

        val validated = InstanceUrlSupport.normalizeAndValidate(request.url)
        if (validated.errorCode != CommonErrorCode.OK) {
            return Result.error(validated.errorCode, *validated.args)
        }
        val normalizedUrl = checkNotNull(validated.data)

        val probe = instanceProbeService.probe(normalizedUrl)
        if (!probe.reachable) {
            val errorCode = probe.errorCode ?: InstanceErrorCode.INSTANCE_URL_UNREACHABLE
            return Result.error(errorCode, probe.detail ?: "")
        }

        return bootstrapService.saveDraft(instanceSetupStep) {
            Result.success(InstanceDraft(url = normalizedUrl))
        }
    }
}
