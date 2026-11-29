package com.mewrix.flowloom.core.bootstrap

/**
 * 引导的阶段，保存在内存中。
 * - 初次部署（`admin.json` 未重置）：按 `EDITING → CONFIRMING → INITIALIZED` 前进（确认失败时回到 `EDITING`）；
 * - 版本升级（`admin.json` 已重置但存在步骤配置缺失）：进入 `UPGRADING`，补齐缺失步骤即自动转为 `INITIALIZED`。
 */
enum class BootstrapPhase {
    /** 引导中（管理员初始凭据尚未重置），草稿可以修改 */
    EDITING,

    /** 正在把配置写入持久化存储，拒绝并发修改与重复提交 */
    CONFIRMING,

    /** 已完成过初次引导，但仍有步骤配置缺失（如升级新增实例 URL），需补齐后解锁应用 */
    UPGRADING,

    /** 引导与全部必需步骤配置均已完成，引导接口全部锁定 */
    INITIALIZED
}
