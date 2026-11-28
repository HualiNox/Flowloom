package com.mewrix.flowloom.core.bootstrap

/**
 * 引导的阶段，保存在内存中。阶段只会按 EDITING → CONFIRMING → INITIALIZED 前进，
 * 唯一的例外是确认失败时从 CONFIRMING 回到 EDITING。
 * 启动时由 admin.json 的重置标记决定是 EDITING 还是 INITIALIZED。
 */
enum class BootstrapPhase {
    /** 引导中，草稿可以修改 */
    EDITING,

    /** 正在把草稿写入文件，拒绝修改和重复确认 */
    CONFIRMING,

    /** 引导已完成，引导接口全部锁定 */
    INITIALIZED
}
