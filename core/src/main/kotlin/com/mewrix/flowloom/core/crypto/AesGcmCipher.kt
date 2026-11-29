package com.mewrix.flowloom.core.crypto

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 内部使用的 AES-256-GCM 加解密工具，负责随机密钥生成、随机 IV 分配、
 * 认证数据（AAD）绑定以及带版本头的二进制密文编解码。
 *
 * 密文二进制格式：`[1 字节版本号 (0x01)][12 字节随机 IV][AES-GCM 密文与 16 字节认证标签]`。
 */
internal class AesGcmCipher(
    private val secureRandom: SecureRandom = SecureRandom()
) {
    companion object {
        private const val ALGORITHM = "AES"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val FORMAT_VERSION: Byte = 1
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BYTES = 16
        private const val TAG_BITS = TAG_BYTES * 8
        private const val HEADER_BYTES = 1 + IV_BYTES
        private const val MIN_PAYLOAD_BYTES = HEADER_BYTES + TAG_BYTES
    }

    /**
     * 生成 256 位随机 AES 密钥字节数组。
     *
     * @return 长度为 32 字节的随机密钥材料
     */
    fun generateKeyBytes(): ByteArray =
        ByteArray(KEY_BYTES).also { bytes ->
            secureRandom.nextBytes(bytes)
        }

    /**
     * 将原始字节数组校验并包装为 AES [SecretKey]。
     *
     * @param keyBytes 原始密钥字节数组，长度必须为 32 字节
     * @return 构造完成的 AES [SecretKey]
     * @throws CryptoException 密钥长度不符合 AES-256 要求时抛出
     */
    fun toSecretKey(keyBytes: ByteArray): SecretKey {
        if (keyBytes.size != KEY_BYTES) {
            throw CryptoException("Invalid AES-256 key length: expected $KEY_BYTES bytes, got ${keyBytes.size}")
        }
        return SecretKeySpec(keyBytes, ALGORITHM)
    }

    /**
     * 使用 AES-256-GCM 加密明文字节数组，并输出带版本头与随机 IV 的完整密文载荷。
     *
     * @param key AES-256 密钥
     * @param plaintext 待加密的明文字节数组
     * @param aad 可选的附加认证数据，不加密但参与完整性校验，为空或 null 时不附加
     * @return 带版本头、随机 IV 与认证标签的密文字节数组
     * @throws CryptoException 加密执行失败时抛出
     */
    fun encrypt(key: SecretKey, plaintext: ByteArray, aad: ByteArray? = null): ByteArray {
        val iv = ByteArray(IV_BYTES)
        secureRandom.nextBytes(iv)

        val encrypted = try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            if (aad != null && aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            cipher.doFinal(plaintext)
        } catch (ex: GeneralSecurityException) {
            throw CryptoException("AES-GCM encryption failed", ex)
        }

        return ByteArray(HEADER_BYTES + encrypted.size).apply {
            this[0] = FORMAT_VERSION
            System.arraycopy(iv, 0, this, 1, IV_BYTES)
            System.arraycopy(encrypted, 0, this, HEADER_BYTES, encrypted.size)
        }
    }

    /**
     * 校验版本头与认证标签，并解密 AES-256-GCM 密文载荷。
     *
     * @param key AES-256 密钥
     * @param payload 待解密的完整密文字节数组
     * @param aad 附加认证数据，必须与加密时一致
     * @return 解密后的明文字节数组
     * @throws CryptoException 密文格式非法、版本不支持、认证标签校验失败或 AAD 不匹配时抛出
     */
    fun decrypt(key: SecretKey, payload: ByteArray, aad: ByteArray? = null): ByteArray {
        if (payload.size < MIN_PAYLOAD_BYTES) {
            throw CryptoException("Ciphertext payload is too short: ${payload.size} bytes")
        }
        val version = payload[0]
        if (version != FORMAT_VERSION) {
            throw CryptoException("Unsupported ciphertext format version: $version")
        }

        val iv = payload.copyOfRange(1, HEADER_BYTES)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            if (aad != null && aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            cipher.doFinal(payload, HEADER_BYTES, payload.size - HEADER_BYTES)
        } catch (ex: GeneralSecurityException) {
            throw CryptoException("AES-GCM decryption failed", ex)
        }
    }

    /**
     * 按长度前缀拼接多个字符串片段，构造防拼接歧义的 AAD 字节数组。
     *
     * @param parts 按顺序参与绑定的标识片段，null 会被视为独立标记以区分缺失与空字符串
     * @return 编码后的 AAD 字节数组
     */
    fun encodeAad(vararg parts: String?): ByteArray {
        val encodedParts = parts.map { part -> part?.toByteArray(Charsets.UTF_8) }
        val totalSize = encodedParts.sumOf { bytes ->
            1 + if (bytes != null) Int.SIZE_BYTES + bytes.size else 0
        }
        val buffer = ByteBuffer.allocate(totalSize)
        for (bytes in encodedParts) {
            if (bytes == null) {
                buffer.put(0)
            } else {
                buffer.put(1)
                buffer.putInt(bytes.size)
                buffer.put(bytes)
            }
        }
        return buffer.array()
    }
}
