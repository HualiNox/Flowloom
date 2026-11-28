package com.mewrix.flowloom.core.bootstrap.instance

import java.util.UUID

/**
 * 实例基本信息。
 * 引导是否完成不记录在这里，以管理员凭据的重置标记为准。
 */
data class InstanceConfig(
    /** 实例的唯一标识，首次创建后不再变化 */
    val instanceId: UUID
) {
    companion object {
        fun createDefault(): InstanceConfig =
            InstanceConfig(
                instanceId = UUID.randomUUID()
            )
    }
}
