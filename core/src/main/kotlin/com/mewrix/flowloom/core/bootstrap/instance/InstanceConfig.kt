package com.mewrix.flowloom.core.bootstrap.instance

import java.util.UUID

/**
 * 实例基本信息。
 * 引导是否完成不记录在这里，以管理员凭据的重置标记为准。
 *
 * @property instanceId 实例的唯一标识，首次创建后不再变化
 * @property url 实例对外访问基础 URL（同时用于 Web 与 Agent 接入后端），如 `https://flowloom.example.com`
 */
data class InstanceConfig(
    val instanceId: UUID,
    val url: String? = null
) {
    companion object {
        /**
         * 创建默认实例配置（生成全新随机 [instanceId]，初始 URL 为空）。
         *
         * @return 新的默认 [InstanceConfig]
         */
        fun createDefault(): InstanceConfig =
            InstanceConfig(
                instanceId = UUID.randomUUID()
            )
    }
}
