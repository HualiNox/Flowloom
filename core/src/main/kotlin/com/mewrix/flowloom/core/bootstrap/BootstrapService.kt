package com.mewrix.flowloom.core.bootstrap

import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.ConfirmBootstrapResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.GetStatusResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.SetupStepStatus
import com.mewrix.flowloom.core.bootstrap.instance.InstanceDraft
import com.mewrix.flowloom.core.bootstrap.instance.InstanceService
import com.mewrix.flowloom.core.bootstrap.step.SetupStep
import com.mewrix.flowloom.core.bootstrap.step.StepState
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.storage.StorageException
import com.mewrix.flowloom.core.user.UserService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * 管理引导向导。
 *
 * - 初次引导期间各步骤数据只保存在内存草稿中，最后一步为重置管理员账号（[confirm]），
 *   校验通过后按顺序持久化各步骤草稿与管理员凭据；
 * - 若管理员凭据已重置但存在步骤配置缺失（`any(step) != COMPLETED`），进入 [BootstrapPhase.UPGRADING] 升级补齐阶段，
 *   补齐最后一项缺失步骤时直接持久化并转为 [BootstrapPhase.INITIALIZED]，无需重设管理员密码。
 *
 * 并发约定：[phase] 和 [drafts] 只在持有 [lock] 时读写；[snapshot] 是不可变对象，
 * 每次状态变化后整体替换，所以读取（状态接口、过滤器）不需要加锁。
 */
@Service
class BootstrapService(
    private val instanceService: InstanceService,
    private val userService: UserService,
    registeredSteps: List<SetupStep<*>>
) {
    companion object {
        /** 持久化实例信息失败时返回的 failedStep */
        private const val INSTANCE_STEP_ID = "instance"

        /** 持久化管理员账号失败时返回的 failedStep */
        private const val ADMIN_STEP_ID = "admin"
    }

    private val log: Logger = LoggerFactory.getLogger(BootstrapService::class.java)

    /** 按 [SetupStep.order] 排好序的草稿步骤，启动时检查 ID 不重复、依赖都排在前面 */
    private val steps: List<SetupStep<*>> = registeredSteps.sortedBy { it.order }.also(::checkStepDefinitions)
    private val stepsById: Map<String, SetupStep<*>> = steps.associateBy { it.id }

    private val lock = Any()

    /** 各步骤已保存的草稿，key 是步骤 ID。只在持有 [lock] 时读写。 */
    private val drafts = mutableMapOf<String, Any>()

    /**
     * 当前阶段，只在持有 [lock] 时读写。
     * - 管理员凭据未重置：`EDITING`（首次启动）
     * - 管理员凭据已重置且存在未完成步骤：`UPGRADING`（升级补齐）
     * - 管理员凭据已重置且全部步骤就绪：`INITIALIZED`
     */
    private var phase: BootstrapPhase = resolveInitialPhase()

    /** 当前状态的快照，供无锁读取 */
    @Volatile
    private var snapshot: GetStatusResponse = buildSnapshot()

    /** 返回内存中的状态快照，不访问持久化存储 */
    fun snapshot(): GetStatusResponse = snapshot

    /** 引导是否已完成，基于内存快照，不访问持久化存储，每个请求都会调用 */
    fun isInitialized(): Boolean = snapshot.phase == BootstrapPhase.INITIALIZED

    /**
     * 在更新持久化配置后刷新内存状态快照，并根据各步骤完成度同步维护 `UPGRADING` / `INITIALIZED` 状态。
     *
     * @return 刷新后的最新 [GetStatusResponse]
     */
    fun refreshSnapshot(): GetStatusResponse =
        synchronized(lock) {
            if (phase == BootstrapPhase.UPGRADING && steps.all { it.isConfigured() }) {
                phase = BootstrapPhase.INITIALIZED
            } else if (phase == BootstrapPhase.INITIALIZED && steps.any { !it.isConfigured() }) {
                phase = BootstrapPhase.UPGRADING
            }
            publishSnapshot()
        }

    /**
     * 读取指定步骤当前暂存在内存中的草稿（引导完成后会被清空）。
     *
     * @param step 目标引导步骤定义
     * @return 当前草稿；尚未填写或已清空时返回 null
     */
    @Suppress("UNCHECKED_CAST")
    fun <D : Any> getDraft(step: SetupStep<D>): D? =
        synchronized(lock) {
            require(step in steps) { "Setup step ${step.id} is not registered" }
            drafts[step.id] as D?
        }

    /**
     * 写入或覆盖某个步骤的配置：
     * - 在 [BootstrapPhase.EDITING] 阶段：保存为内存草稿，待 [confirm] 时统一落盘；
     * - 在 [BootstrapPhase.UPGRADING] 阶段：仅允许补齐尚处于缺失状态的步骤，直接落盘持久化，
     *   当所有步骤均为 COMPLETED 时自动切换为 [BootstrapPhase.INITIALIZED]。
     *
     * @param step 目标引导步骤定义
     * @param prepare 校验请求并生成草稿，在锁内执行，保证校验和保存之间阶段不会变化
     * @return 保存后的快照
     */
    fun <D : Any> saveDraft(step: SetupStep<D>, prepare: () -> Result<D>): Result<GetStatusResponse> {
        require(step in steps) { "Setup step ${step.id} is not registered" }

        val upgradingDraft: D = synchronized(lock) {
            when (phase) {
                BootstrapPhase.INITIALIZED -> return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                BootstrapPhase.CONFIRMING -> return Result.error(BootstrapErrorCode.BOOTSTRAP_CONFIRMING)
                BootstrapPhase.EDITING -> {
                    val missing = step.dependsOn.filterNot(drafts::containsKey)
                    if (missing.isNotEmpty()) {
                        return Result.error(BootstrapErrorCode.STEP_NOT_READY, missing.joinToString())
                    }

                    val prepared = prepare()
                    if (prepared.errorCode != CommonErrorCode.OK) {
                        return Result.error(prepared.errorCode, *prepared.args)
                    }

                    drafts[step.id] = checkNotNull(prepared.data) { "Setup step ${step.id} returned no draft" }
                    return Result.success(publishSnapshot())
                }

                BootstrapPhase.UPGRADING -> {
                    if (step.isConfigured()) {
                        return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                    }
                    val missing = step.dependsOn.filterNot { dep -> stepsById[dep]?.isConfigured() == true }
                    if (missing.isNotEmpty()) {
                        return Result.error(BootstrapErrorCode.STEP_NOT_READY, missing.joinToString())
                    }

                    val prepared = prepare()
                    if (prepared.errorCode != CommonErrorCode.OK) {
                        return Result.error(prepared.errorCode, *prepared.args)
                    }

                    phase = BootstrapPhase.CONFIRMING
                    publishSnapshot()
                    checkNotNull(prepared.data) { "Setup step ${step.id} returned no draft" }
                }
            }
        }

        val committed = try {
            tryWrite(step.id) { step.commit(upgradingDraft) }
        } catch (ex: RuntimeException) {
            reopenPhase(BootstrapPhase.UPGRADING)
            throw ex
        }
        if (!committed) {
            reopenPhase(BootstrapPhase.UPGRADING)
            return Result.error(BootstrapErrorCode.CONFIRM_FAILED, step.id)
        }

        val updatedSnapshot = synchronized(lock) {
            phase = if (steps.all { it.isConfigured() }) BootstrapPhase.INITIALIZED else BootstrapPhase.UPGRADING
            drafts.clear()
            publishSnapshot()
        }
        step.afterConfirmed(upgradingDraft)
        return Result.success(updatedSnapshot)
    }

    /**
     * 重置管理员账号并结束引导，是向导的最后一步。
     *
     * 1. 在锁内检查阶段和草稿是否齐全，并校验管理员请求（包括当前密码），然后切换到 CONFIRMING；
     * 2. 在锁外依次持久化各步骤的草稿（包括实例与数据库配置），最后持久化管理员凭据；
     * 3. 全部成功后切换到 INITIALIZED 并清空草稿。
     *
     * 持久化放在锁外，是为了让状态接口读取快照时不被存储 I/O 阻塞；
     * CONFIRMING 阶段会拒绝其他修改和重复确认，所以不会有并发写入。
     *
     * 持久化失败时回到编辑阶段并保留草稿，可以直接重试。管理员凭据的重置标记最后写入，
     * 在它写入前，已写入的其他配置不会被当作引导完成，下次确认时覆盖。
     */
    fun confirm(request: ResetAdminAccountRequest): Result<ConfirmBootstrapResponse> {
        val (pending, newPasswordHash) = synchronized(lock) {
            when (phase) {
                BootstrapPhase.INITIALIZED -> return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                BootstrapPhase.UPGRADING -> return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                BootstrapPhase.CONFIRMING -> return Result.error(BootstrapErrorCode.BOOTSTRAP_CONFIRMING)
                BootstrapPhase.EDITING -> Unit
            }

            val incomplete = steps.map { it.id }.filterNot(drafts::containsKey)
            if (incomplete.isNotEmpty()) {
                return Result.error(BootstrapErrorCode.BOOTSTRAP_INCOMPLETE, incomplete.joinToString())
            }

            val verified = userService.verifyAdminReset(request)
            if (verified.errorCode != CommonErrorCode.OK) {
                return Result.error(verified.errorCode, *verified.args)
            }

            // 在锁内把待写入的草稿取成列表，释放锁后只使用这份列表（草稿对象本身不会再被修改）
            phase = BootstrapPhase.CONFIRMING
            publishSnapshot()
            steps.map { it.unchecked() to drafts.getValue(it.id) } to checkNotNull(verified.data)
        }

        val failedStep = try {
            commitAll(pending, request.username, newPasswordHash)
        } catch (ex: RuntimeException) {
            // 非预期异常也要退出 CONFIRMING，否则之后所有修改都会被拒绝
            reopenPhase(BootstrapPhase.EDITING)
            throw ex
        }
        if (failedStep != null) {
            reopenPhase(BootstrapPhase.EDITING)
            return Result.error(
                BootstrapErrorCode.CONFIRM_FAILED,
                failedStep,
                data = ConfirmBootstrapResponse(failedStep = failedStep)
            )
        }

        synchronized(lock) {
            phase = BootstrapPhase.INITIALIZED
            drafts.clear()
            publishSnapshot()
        }
        pending.forEach { (step, draft) -> step.afterConfirmed(draft) }

        return Result.success(ConfirmBootstrapResponse(restartRequired = steps.any { it.requiresRestart }))
    }

    /**
     * 按顺序持久化：各步骤草稿（按 order，含数据库与实例配置）→ 管理员账号。
     * 若未注册 `instance` 步骤，则先兜底持久化默认实例信息。
     * 遇到第一个失败就停止，后面的不再写。
     *
     * @return 写入失败的步骤 ID，全部成功时返回 null
     */
    private fun commitAll(
        pending: List<Pair<SetupStep<Any>, Any>>,
        adminUsername: String,
        adminPasswordHash: String
    ): String? {
        if (pending.none { (step, _) -> step.id == INSTANCE_STEP_ID }) {
            if (!tryWrite(INSTANCE_STEP_ID) { instanceService.persist() }) {
                return INSTANCE_STEP_ID
            }
        }
        for ((step, draft) in pending) {
            if (!tryWrite(step.id) { step.commit(draft) }) {
                return step.id
            }
        }
        // 最后写入，写入成功即代表引导完成
        if (!tryWrite(ADMIN_STEP_ID) { userService.saveAdminAccount(adminUsername, adminPasswordHash) }) {
            return ADMIN_STEP_ID
        }
        return null
    }

    /** 执行一次持久化操作，存储异常只记录日志并返回 false，其他异常照常抛出 */
    private fun tryWrite(stepId: String, write: () -> Unit): Boolean =
        try {
            write()
            true
        } catch (ex: StorageException) {
            log.error("Could not save bootstrap step $stepId", ex)
            false
        }

    /** 确认或升级提交失败后恢复到目标可编辑阶段 */
    private fun reopenPhase(targetPhase: BootstrapPhase) {
        synchronized(lock) {
            phase = targetPhase
            publishSnapshot()
        }
    }

    /** 根据管理员凭据重置状态与各步骤配置完整度判定启动初始阶段 */
    private fun resolveInitialPhase(): BootstrapPhase =
        if (!userService.adminCredentialsReset()) {
            BootstrapPhase.EDITING
        } else if (steps.any { !it.isConfigured() }) {
            BootstrapPhase.UPGRADING
        } else {
            BootstrapPhase.INITIALIZED
        }

    /** 根据当前阶段和草稿生成新快照并发布，必须在持有 [lock] 时调用 */
    private fun publishSnapshot(): GetStatusResponse =
        buildSnapshot().also { snapshot = it }

    private fun buildSnapshot(): GetStatusResponse {
        val editing = phase == BootstrapPhase.EDITING
        val upgrading = phase == BootstrapPhase.UPGRADING
        val persistedStage = upgrading || phase == BootstrapPhase.INITIALIZED
        val instanceSnapshot = instanceService.snapshot()
        val instanceUrl = (drafts[INSTANCE_STEP_ID] as? InstanceDraft)?.url
            ?: instanceSnapshot.url?.takeIf { it.isNotBlank() }

        return GetStatusResponse(
            instanceId = instanceSnapshot.instanceId,
            instanceUrl = instanceUrl,
            phase = phase,
            canConfirm = editing && steps.all { it.id in drafts },
            steps = steps.map { step ->
                val draft = drafts[step.id]
                val configured = if (persistedStage) step.isConfigured() else draft != null
                val dependenciesReady = step.dependsOn.all { dep ->
                    if (persistedStage) stepsById[dep]?.isConfigured() == true else dep in drafts
                }
                SetupStepStatus(
                    id = step.id,
                    order = step.order,
                    state = if (configured) StepState.COMPLETED else StepState.PENDING,
                    editable = (editing || (upgrading && !configured)) && dependenciesReady,
                    dependsOn = step.dependsOn,
                    requiresRestart = step.requiresRestart,
                    summary = draft?.let(step.unchecked()::summarize)
                        ?: if (persistedStage && configured) step.persistedSummary() else null
                )
            }
        )
    }
}

/** 草稿按步骤 ID 存放，取出时的类型由步骤自己保证。 */
@Suppress("UNCHECKED_CAST")
private fun SetupStep<*>.unchecked(): SetupStep<Any> = this as SetupStep<Any>

/** 启动时检查步骤定义：ID 不能重复，依赖的步骤必须排在前面（也就不会有循环依赖） */
private fun checkStepDefinitions(steps: List<SetupStep<*>>) {
    val earlierSteps = mutableSetOf<String>()
    for (step in steps) {
        check(step.id !in earlierSteps) { "Duplicate setup step id: ${step.id}" }
        check(step.dependsOn.all { it in earlierSteps }) {
            "Setup step ${step.id} must be ordered after its dependencies ${step.dependsOn}"
        }
        earlierSteps += step.id
    }
}
