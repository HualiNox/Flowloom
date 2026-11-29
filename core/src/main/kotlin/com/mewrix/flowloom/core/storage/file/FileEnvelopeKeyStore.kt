package com.mewrix.flowloom.core.storage.file

import com.mewrix.flowloom.core.crypto.EnvelopeKeyStore
import com.mewrix.flowloom.core.crypto.SecretChannelSpec
import org.springframework.stereotype.Component

/**
 * 基于本地文件的 [EnvelopeKeyStore] 实现：
 * - 主密钥（KEK）保存在 `secrets/master.key`（仅所有者可读写）
 * - 各通道被主密钥包裹后的数据密钥（DEK）按 [SecretChannelSpec.keyPath] 保存（仅所有者可读写）
 *
 * @param fileService 底层本地文件读写服务
 */
@Component
class FileEnvelopeKeyStore(
    private val fileService: FileService
) : EnvelopeKeyStore {
    companion object {
        private const val MASTER_KEY_PATH = "secrets/master.key"
    }

    /**
     * 从本地密钥文件读取主密钥字节数组。
     *
     * @return 主密钥字节数组；文件不存在时返回 null
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取文件失败时抛出
     */
    override fun loadMasterKey(): ByteArray? = fileService.loadBytes(MASTER_KEY_PATH)

    /**
     * 将主密钥写入本地文件，并限制目录（700）与文件（600）仅所有者可访问。
     *
     * @param masterKey 待保存的主密钥字节数组，不能为空
     * @throws IllegalArgumentException 主密钥为空时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入文件失败时抛出
     */
    override fun saveMasterKey(masterKey: ByteArray) {
        require(masterKey.isNotEmpty()) { "Master key must not be empty" }
        fileService.saveToBytes(MASTER_KEY_PATH, masterKey, ownerOnlyAccess = true)
    }

    /**
     * 从通道对应的本地密钥文件读取包裹后的通道密钥字节数组。
     *
     * @param channel 目标加密通道规格
     * @return 包裹后的通道密钥字节数组；文件不存在时返回 null
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取文件失败时抛出
     * @throws IllegalArgumentException 通道路径配置非法时抛出
     */
    override fun loadChannelKey(channel: SecretChannelSpec): ByteArray? =
        fileService.loadBytes(channel.keyPath)

    /**
     * 将包裹后的通道密钥写入通道对应的本地文件，并限制目录（700）与文件（600）仅所有者可访问。
     *
     * @param channel 目标加密通道规格
     * @param wrappedKey 经主密钥加密包裹后的通道密钥字节数组，不能为空
     * @throws IllegalArgumentException 包裹后的密钥为空或通道路径配置非法时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入文件失败时抛出
     */
    override fun saveChannelKey(channel: SecretChannelSpec, wrappedKey: ByteArray) {
        require(wrappedKey.isNotEmpty()) { "Wrapped channel key for '${channel.id}' must not be empty" }
        fileService.saveToBytes(channel.keyPath, wrappedKey, ownerOnlyAccess = true)
    }

    /**
     * 删除指定通道的本地密钥文件。
     *
     * @param channel 目标加密通道规格
     * @return 文件存在并删除成功返回 true，否则返回 false
     * @throws com.mewrix.flowloom.core.storage.StorageException 删除文件失败时抛出
     * @throws IllegalArgumentException 通道路径配置非法时抛出
     */
    override fun deleteChannelKey(channel: SecretChannelSpec): Boolean =
        fileService.delete(channel.keyPath)
}
