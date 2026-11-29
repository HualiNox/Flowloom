package com.mewrix.flowloom.core.database

/**
 * 已持久化数据库配置的存储抽象。上层数据库模块不感知具体存储介质、路径或底层 I/O 异常。
 */
interface DatabaseConfigStore {
    /**
     * 检查数据库配置是否已持久化存在。
     *
     * @return 配置已存在返回 true，否则返回 false
     */
    fun exists(): Boolean

    /**
     * 读取已保存的数据库配置；尚未配置时返回 null。
     *
     * @return 已保存的 [DatabaseConfig]；未配置时返回 null
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取或反序列化失败时抛出
     */
    fun load(): DatabaseConfig?

    /**
     * 保存数据库配置（存在时覆盖）。
     * 实现方应保证最小文件访问权限，避免敏感配置被非所有者读取。
     *
     * @param config 待持久化的数据库配置（密码应为密文）
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入或序列化失败时抛出
     */
    fun save(config: DatabaseConfig)
}
