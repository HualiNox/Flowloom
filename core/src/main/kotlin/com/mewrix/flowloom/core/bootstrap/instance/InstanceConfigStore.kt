package com.mewrix.flowloom.core.bootstrap.instance

/**
 * 实例配置的持久化抽象。上层不感知具体存储介质（如本地文件或外部配置中心）。
 */
interface InstanceConfigStore {
    /**
     * 读取已保存的实例配置；尚未持久化时返回 null。
     * 读取或反序列化失败时抛出 [com.mewrix.flowloom.core.storage.StorageException]。
     */
    fun load(): InstanceConfig?

    /**
     * 保存实例配置（存在时覆盖）。
     * 写入失败时抛出 [com.mewrix.flowloom.core.storage.StorageException]。
     */
    fun save(config: InstanceConfig)
}
