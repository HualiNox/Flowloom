package com.mewrix.flowloom.core.crypto

import com.mewrix.flowloom.core.common.codec.EncodingSupport
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.SecretKey
import kotlin.concurrent.withLock

/**
 * 信封加密通道管理器，负责按需初始化并管理主密钥（KEK）与各持久化通道的数据密钥（DEK）。
 *
 * 主密钥与通道密钥采用懒加载策略：仅在首次通过 [getChannel] 申请某条持久化通道时
 * 才向 [envelopeKeyStore] 读取或初始化密钥材料，并在内存中缓存已解包的通道实例。
 *
 * @param envelopeKeyStore 信封密钥材料的持久化抽象
 */
@Component
class SecretChannelManager(
    private val envelopeKeyStore: EnvelopeKeyStore
) {
    companion object {
        private const val WRAP_AAD_DOMAIN = "dek-wrap"
        private const val PAYLOAD_AAD_DOMAIN = "channel-payload"
        private const val TEXT_CIPHER_PREFIX = "v1:"
    }

    private val cipher = AesGcmCipher()
    private val channels = ConcurrentHashMap<SecretChannelSpec, SecretChannel>()
    private val keyLock = ReentrantLock()

    @Volatile
    private var cachedMasterKey: SecretKey? = null

    /**
     * 获取或懒加载指定规格对应的持久化加密通道。
     * 同一规格的通道实例在进程生命周期内复用且线程安全。
     *
     * @param spec 目标加密通道规格
     * @return 已就绪的 [SecretChannel] 实例
     * @throws CryptoException 主密钥格式非法或通道密钥解包/生成失败时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取或保存底层密钥材料失败时抛出
     */
    fun getChannel(spec: SecretChannelSpec): SecretChannel {
        channels[spec]?.let { return it }

        return keyLock.withLock {
            channels[spec]?.let { return@withLock it }

            val masterKey = loadOrCreateMasterKey()
            val channelKey = loadOrCreateChannelKey(spec, masterKey)
            EnvelopeSecretChannel(spec, channelKey, cipher).also { channel ->
                channels[spec] = channel
            }
        }
    }

    /**
     * 加载或首次生成主密钥（KEK）。
     * 方法本身不加锁，调用方必须已持有 [keyLock]；仅在持久化成功后再写入内存缓存，
     * 避免落盘失败后缓存未持久化的密钥。
     *
     * @return 可用的 AES-256 主密钥
     * @throws IllegalStateException 当前线程未持有 [keyLock] 时抛出
     * @throws CryptoException 已保存的主密钥字节长度非法时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取或保存主密钥失败时抛出
     */
    private fun loadOrCreateMasterKey(): SecretKey {
        check(keyLock.isHeldByCurrentThread) { "keyLock must be held when loading or creating master key" }
        cachedMasterKey?.let { return it }

        val existingBytes = envelopeKeyStore.loadMasterKey()
        if (existingBytes != null) {
            return try {
                cipher.toSecretKey(existingBytes).also { cachedMasterKey = it }
            } finally {
                existingBytes.fill(0)
            }
        }

        val generatedBytes = cipher.generateKeyBytes()
        return try {
            envelopeKeyStore.saveMasterKey(generatedBytes)
            cipher.toSecretKey(generatedBytes).also { cachedMasterKey = it }
        } finally {
            generatedBytes.fill(0)
        }
    }

    /**
     * 加载并解包通道数据密钥（DEK）；若尚不存在则生成新 DEK 并由主密钥包裹后持久化。
     * 方法本身不加锁，调用方必须已持有 [keyLock]。
     *
     * @param spec 目标加密通道规格
     * @param masterKey 用于加解密包裹 DEK 的主密钥（KEK）
     * @return 解包后的通道数据密钥（DEK）
     * @throws IllegalStateException 当前线程未持有 [keyLock] 时抛出
     * @throws CryptoException 已保存的通道密钥解包失败或长度非法时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取或保存通道密钥失败时抛出
     */
    private fun loadOrCreateChannelKey(spec: SecretChannelSpec, masterKey: SecretKey): SecretKey {
        check(keyLock.isHeldByCurrentThread) { "keyLock must be held when loading or creating channel key" }
        val wrapAad = cipher.encodeAad(WRAP_AAD_DOMAIN, spec.id)
        val wrappedBytes = envelopeKeyStore.loadChannelKey(spec)
        if (wrappedBytes != null) {
            val dekBytes = cipher.decrypt(masterKey, wrappedBytes, wrapAad)
            return try {
                cipher.toSecretKey(dekBytes)
            } finally {
                dekBytes.fill(0)
            }
        }

        val dekBytes = cipher.generateKeyBytes()
        return try {
            val newlyWrapped = cipher.encrypt(masterKey, dekBytes, wrapAad)
            envelopeKeyStore.saveChannelKey(spec, newlyWrapped)
            cipher.toSecretKey(dekBytes)
        } finally {
            dekBytes.fill(0)
        }
    }

    /**
     * 基于通道专属 DEK 与通道 AAD 的 [SecretChannel] 实现。
     *
     * @param spec 通道规格定义
     * @param channelKey 通道数据密钥（DEK）
     * @param cipher 底层 AES-256-GCM 编解码器
     */
    private class EnvelopeSecretChannel(
        override val spec: SecretChannelSpec,
        private val channelKey: SecretKey,
        private val cipher: AesGcmCipher
    ) : SecretChannel {
        private val baseAad = cipher.encodeAad(PAYLOAD_AAD_DOMAIN, spec.id, null)

        /**
         * 使用通道密钥加密原始字节数组。
         *
         * @param plaintext 明文字节数组
         * @param context 可选的业务上下文标识
         * @return 密文字节数组
         * @throws CryptoException 加密失败时抛出
         */
        override fun encrypt(plaintext: ByteArray, context: String?): ByteArray =
            cipher.encrypt(channelKey, plaintext, payloadAad(context))

        /**
         * 使用通道密钥解密并校验密文字节数组。
         *
         * @param ciphertext 密文字节数组
         * @param context 可选的业务上下文标识
         * @return 明文字节数组
         * @throws CryptoException 解密或完整性校验失败时抛出
         */
        override fun decrypt(ciphertext: ByteArray, context: String?): ByteArray =
            cipher.decrypt(channelKey, ciphertext, payloadAad(context))

        /**
         * 使用通道密钥加密 UTF-8 文本并输出带版本前缀的 Base64 密文。
         *
         * @param plaintext 明文字符串
         * @param context 可选的业务上下文标识
         * @return 形如 `v1:<base64>` 的密文字符串
         * @throws CryptoException 加密失败时抛出
         */
        override fun encryptText(plaintext: String, context: String?): String {
            val encrypted = encrypt(plaintext.toByteArray(Charsets.UTF_8), context)
            return TEXT_CIPHER_PREFIX + EncodingSupport.encodeBase64(encrypted)
        }

        /**
         * 解码并解密带版本前缀的 Base64 密文字符串。
         *
         * @param ciphertext 形如 `v1:<base64>` 的密文字符串
         * @param context 可选的业务上下文标识
         * @return 解密后的 UTF-8 明文字符串
         * @throws CryptoException 文本格式非法、Base64 解码失败或密文校验失败时抛出
         */
        override fun decryptText(ciphertext: String, context: String?): String {
            if (!ciphertext.startsWith(TEXT_CIPHER_PREFIX)) {
                throw CryptoException("Unsupported encrypted text format for channel '${spec.id}'")
            }
            val encoded = ciphertext.removePrefix(TEXT_CIPHER_PREFIX)
            val payload = try {
                EncodingSupport.decodeBase64(encoded)
            } catch (ex: IllegalArgumentException) {
                throw CryptoException("Invalid Base64 ciphertext for channel '${spec.id}'", ex)
            }
            return decrypt(payload, context).toString(Charsets.UTF_8)
        }

        /**
         * 构造数据加解密使用的 AAD；无额外上下文时复用预编码的基础 AAD。
         *
         * @param context 可选的业务上下文标识
         * @return AAD 字节数组
         */
        private fun payloadAad(context: String?): ByteArray =
            if (context == null) {
                baseAad
            } else {
                cipher.encodeAad(PAYLOAD_AAD_DOMAIN, spec.id, context)
            }
    }
}
