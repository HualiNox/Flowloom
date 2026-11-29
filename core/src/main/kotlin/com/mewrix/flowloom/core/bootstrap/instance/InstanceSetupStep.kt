package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.bootstrap.step.SetupStep
import org.springframework.stereotype.Component

/**
 * 实例基础配置引导步骤（位于数据库配置之后、管理员密码重置之前）。
 *
 * 在确认引导（`confirm`）阶段将草稿中的实例对外 URL 持久化到 [InstanceConfigStore]。
 * 因为实例 URL 更新后即时生效，本步骤不需要重启服务（[requiresRestart] 为 false）。
 *
 * @param instanceService 实例配置管理服务
 */
@Component
class InstanceSetupStep(
    private val instanceService: InstanceService
) : SetupStep<InstanceDraft> {
    override val id: String = "instance"
    override val order: Int = 20
    override val requiresRestart: Boolean = false

    /**
     * 检查实例对外访问 URL 是否已配置并持久化。
     *
     * @return URL 非空返回 true，缺失时返回 false
     */
    override fun isConfigured(): Boolean =
        !instanceService.snapshot().url.isNullOrBlank()

    /**
     * 在已初始化阶段返回已保存的实例 URL 摘要，供前端读取并在缺失时感知空值。
     *
     * @return 已配置时返回 [InstanceDraftSummary]，缺失时返回 null
     */
    override fun persistedSummary(): Any? =
        instanceService.snapshot().url
            ?.takeIf { it.isNotBlank() }
            ?.let(::InstanceDraftSummary)

    /**
     * 返回供状态快照接口展示的实例配置摘要。
     *
     * @param draft 内存中的实例配置草稿
     * @return [InstanceDraftSummary]
     */
    override fun summarize(draft: InstanceDraft): Any = draft.toSummary()

    /**
     * 确认引导时持久化实例对外访问 URL（连同实例 ID 一并落盘）。
     *
     * @param draft 内存中的实例配置草稿
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入存储失败时抛出
     */
    override fun commit(draft: InstanceDraft) {
        instanceService.persistUrl(draft.url)
    }
}
