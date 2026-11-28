package com.mewrix.flowloom.core.bootstrap.step

import com.mewrix.flowloom.core.storage.StorageException

/** 引导步骤在状态快照中的状态 */
enum class StepState {
    /** 草稿还没有填写 */
    PENDING,

    /** 草稿已填写，或引导已经完成 */
    COMPLETED
}

/**
 * 引导向导中的一个配置步骤，不包含最后一步“重置管理员账号”，
 * 该步骤就是 [com.mewrix.flowloom.core.bootstrap.BootstrapService.confirm] 本身。
 *
 * 引导期间提交的数据只作为草稿 [D] 保存在内存中，确认引导时才由 [commit] 持久化。
 * 实现类注册为 Spring 组件即可被 BootstrapService 收集，不需要修改流程代码。
 *
 * @param D 草稿的类型。草稿不能保存明文密码，状态接口只展示 [summarize] 的结果。
 */
interface SetupStep<D : Any> {
    /** 步骤的唯一标识，同时用于状态快照和错误信息 */
    val id: String

    /** 向导中的顺序，越小越靠前。依赖的步骤必须排在前面，启动时会检查。 */
    val order: Int

    /** 必须先填写草稿的步骤 ID，未满足时不能保存本步骤的草稿 */
    val dependsOn: List<String>
        get() = emptyList()

    /** 确认引导后是否需要重启才能生效 */
    val requiresRestart: Boolean
        get() = false

    /** 状态接口展示的草稿摘要，不能包含密码等敏感信息 */
    fun summarize(draft: D): Any?

    /**
     * 确认引导时把草稿持久化，在管理员账号写入之前按 [order] 依次调用。
     * 失败时抛出 [StorageException]，引导回到编辑阶段，草稿保留。
     * 可能被重复调用（上一次确认写到一半失败后重试），所以必须能覆盖已写入的内容。
     */
    fun commit(draft: D)

    /** 所有配置都持久化成功、引导完成后调用，只做清理，失败不影响确认结果。 */
    fun afterConfirmed(draft: D) {}
}
