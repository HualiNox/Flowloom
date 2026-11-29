package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.bootstrap.BootstrapPhase
import com.mewrix.flowloom.core.bootstrap.step.StepState
import java.util.UUID

/**
 * 引导状态的内存快照，不读取文件。快照不可变，每次修改整体替换，读取时不需要加锁。
 *
 * @property instanceId 实例唯一标识
 * @property instanceUrl 已保存或暂存的实例对外访问基础 URL；尚未配置或缺失时为 null
 * @property phase 当前引导阶段
 * @property canConfirm 处于编辑阶段且所有步骤都已填写时为 true，此时可以提交最后一步（重置管理员账号）
 * @property steps 按顺序排列的引导步骤状态，不包含最后一步“重置管理员账号”
 */
data class GetStatusResponse(
    val instanceId: UUID,
    val instanceUrl: String? = null,
    val phase: BootstrapPhase,
    val canConfirm: Boolean,
    val steps: List<SetupStepStatus>
)

data class SetupStepStatus(
    val id: String,
    val order: Int,
    val state: StepState,
    /** 处于编辑阶段且依赖满足，或已初始化但当前步骤配置缺失时为 true */
    val editable: Boolean,
    val dependsOn: List<String>,
    val requiresRestart: Boolean,

    /** 配置摘要，已脱敏；步骤未填写且未配置时省略 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val summary: Any?
)
