package com.mewrix.flowloom.core.bootstrap.step

import com.mewrix.flowloom.core.storage.StorageException

/** 引导步骤在状态快照中的状态 */
enum class StepState {
    /** 草稿还没有填写，或已初始化实例中该步骤配置缺失 */
    PENDING,

    /** 草稿已填写，或已初始化实例中该步骤配置已就绪 */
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

    /**
     * 检查当前步骤的持久化配置是否已经完整存在。
     * 用于实例处于已初始化阶段时，准确向前端反映各步骤是否缺失必要配置（如升级后缺少实例 URL）。
     *
     * @return 配置已存在返回 true，缺失时返回 false
     */
    fun isConfigured(): Boolean = true

    /**
     * 当实例处于已初始化阶段且内存中已无引导草稿时，返回可供前端读取的已持久化脱敏摘要。
     *
     * @return 脱敏摘要对象；无需展示时返回 null
     */
    fun persistedSummary(): Any? = null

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
