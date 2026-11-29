package com.mewrix.flowloom.core.bootstrap.instance

/**
 * 引导期间暂存在内存中的实例配置草稿。
 *
 * @property url 已规范化的实例对外访问基础 URL
 */
data class InstanceDraft(
    val url: String
) {
    /**
     * 生成供状态快照接口返回的实例配置摘要。
     *
     * @return [InstanceDraftSummary]
     */
    fun toSummary(): InstanceDraftSummary =
        InstanceDraftSummary(url = url)
}

/**
 * 引导状态快照中展示的实例配置摘要。
 *
 * @property url 已规范化的实例对外访问基础 URL
 */
data class InstanceDraftSummary(
    val url: String
)
