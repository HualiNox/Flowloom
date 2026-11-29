package com.mewrix.flowloom.core.crypto

/**
 * 信封加密密钥材料（主密钥 KEK 与各通道被包裹的数据密钥 DEK）的持久化抽象。
 * 上层加密管理模块不感知具体存储介质、文件系统路径或底层 I/O 异常。
 */
interface EnvelopeKeyStore {
    /**
     * 读取已保存的主密钥（KEK）字节数组。
     *
     * @return 主密钥字节数组；尚未初始化主密钥时返回 null
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取底层密钥存储失败时抛出
     */
    fun loadMasterKey(): ByteArray?

    /**
     * 保存主密钥（KEK）字节数组（存在时覆盖）。
     * 实现方应保证仅当前系统所有者可访问该密钥材料。
     *
     * @param masterKey 待保存的主密钥字节数组，不能为空
     * @throws IllegalArgumentException 主密钥为空时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入底层密钥存储失败时抛出
     */
    fun saveMasterKey(masterKey: ByteArray)

    /**
     * 读取指定通道已持久化的（经主密钥包裹后的）数据密钥字节数组。
     *
     * @param channel 目标加密通道规格
     * @return 包裹后的通道密钥字节数组；该通道尚未创建密钥时返回 null
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取底层密钥存储失败时抛出
     */
    fun loadChannelKey(channel: SecretChannelSpec): ByteArray?

    /**
     * 保存指定通道经主密钥包裹后的数据密钥字节数组（存在时覆盖）。
     * 实现方应保证仅当前系统所有者可访问该密钥材料。
     *
     * @param channel 目标加密通道规格
     * @param wrappedKey 经主密钥加密包裹后的通道密钥字节数组，不能为空
     * @throws IllegalArgumentException 包裹后的密钥为空时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入底层密钥存储失败时抛出
     */
    fun saveChannelKey(channel: SecretChannelSpec, wrappedKey: ByteArray)

    /**
     * 删除指定通道的持久化密钥材料；密钥不存在时静默返回 false。
     *
     * @param channel 目标加密通道规格
     * @return 密钥存在并删除成功返回 true，否则返回 false
     * @throws com.mewrix.flowloom.core.storage.StorageException 删除底层密钥存储失败时抛出
     */
    fun deleteChannelKey(channel: SecretChannelSpec): Boolean
}
