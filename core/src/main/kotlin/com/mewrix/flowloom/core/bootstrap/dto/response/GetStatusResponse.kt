package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.bootstrap.BootstrapPhase
import com.mewrix.flowloom.core.bootstrap.step.StepState
import java.util.UUID

/**
 * 引导状态的内存快照，不读取文件。快照不可变，每次修改整体替换，读取时不需要加锁。
 */
data class GetStatusResponse(
    val instanceId: UUID,
    val phase: BootstrapPhase,
    /**
     * 处于编辑阶段且所有步骤都已填写时为 true，此时可以提交最后一步（重置管理员账号）。
     * 没有注册任何步骤时，编辑阶段始终为 true。
     */
    val canConfirm: Boolean,
    /** 按顺序排列的草稿步骤，不包含最后一步“重置管理员账号” */
    val steps: List<SetupStepStatus>
)

data class SetupStepStatus(
    val id: String,
    val order: Int,
    val state: StepState,
    /** 处于编辑阶段且依赖的步骤都已填写时为 true，已填写的步骤也可以再次提交（相当于回退修改） */
    val editable: Boolean,
    val dependsOn: List<String>,
    val requiresRestart: Boolean,

    /** 草稿摘要，已脱敏；步骤还没有填写时省略 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val summary: Any?
)
