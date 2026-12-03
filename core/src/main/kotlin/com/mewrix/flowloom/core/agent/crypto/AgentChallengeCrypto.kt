package com.mewrix.flowloom.core.agent.crypto

import com.mewrix.flowloom.core.common.codec.EncodingSupport
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.springframework.stereotype.Component
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 使用 X25519 密钥协商 + HKDF-SHA256 + AES-256-GCM 加密挑战载荷的结果（密文为 Base64URL）。
 *
 * @property serverPubKey 服务端临时 X25519 公钥（32 字节 Base64URL）
 * @property nonce AES-256-GCM 随机 12 字节 Nonce（Base64URL）
 * @property ciphertext AES-256-GCM 密文与 16 字节认证标签（Base64URL）
 */
data class EncryptedChallengePayload(
    val serverPubKey: String,
    val nonce: String,
    val ciphertext: String
)

/**
 * 使用 X25519 密钥协商 + HKDF-SHA256 + AES-256-GCM 加密二进制响应载荷的结果。
 *
 * @property serverPubKey 服务端临时 X25519 公钥（32 字节 Base64URL）
 * @property nonce AES-256-GCM 随机 12 字节 Nonce（Base64URL）
 * @property ciphertext AES-256-GCM 原始密文字节流（含 16 字节认证标签）
 */
class EncryptedBytesPayload(
    val serverPubKey: String,
    val nonce: String,
    val ciphertext: ByteArray
)

/**
 * Agent 握手与响应通道加解密及验签组件。
 *
 * - 校验客户端临时 X25519 公钥与长期 Ed25519 签名公钥（32 字节 Base64URL）；
 * - 每次响应在内存中生成服务端临时 X25519 密钥对并计算共享秘密；
 * - 通过 HKDF-SHA256（`salt = Q_client || Q_server`，`info = "flowloom-s2c-v1"`）派生 32 字节 AES 密钥；
 * - 使用 `SecureRandom` 生成随机 12 字节 Nonce 并以 AES-256-GCM 加密明文字节流；
 * - 校验客户端对请求体提交的 Ed25519 签名。
 */
@Component
class AgentChallengeCrypto {
    companion object {
        private const val CURVE25519_KEY_BYTES = 32
        private const val ED25519_SIGNATURE_BYTES = Ed25519.SIGNATURE_SIZE
        private const val AES_KEY_BYTES = 32
        private const val GCM_NONCE_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private val HKDF_INFO = "flowloom-s2c-v1".toByteArray(Charsets.UTF_8)
    }

    private val secureRandom = SecureRandom()

    /**
     * 解析并校验 Base64URL 编码的 32 字节 X25519 公钥。
     *
     * @param encoded Base64URL 编码公钥
     * @return 32 字节原始公钥数组；格式或长度非法、全零点时返回 null
     */
    fun parseX25519PublicKey(encoded: String?): ByteArray? {
        val raw = decodeFixedLengthBase64Url(encoded, CURVE25519_KEY_BYTES) ?: return null
        if (raw.all { it == 0.toByte() }) {
            return null
        }
        return try {
            X25519PublicKeyParameters(raw, 0)
            raw
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * 解析并校验 Base64URL 编码的 32 字节 Ed25519 公钥。
     *
     * @param encoded Base64URL 编码公钥
     * @return 32 字节原始公钥数组；格式非法或未通过 RFC 8032 完整公钥校验时返回 null
     */
    fun parseEd25519PublicKey(encoded: String?): ByteArray? {
        val raw = decodeFixedLengthBase64Url(encoded, CURVE25519_KEY_BYTES) ?: return null
        if (!Ed25519.validatePublicKeyFull(raw, 0)) {
            return null
        }
        return raw
    }

    /**
     * 解析并校验 Base64URL 编码的 64 字节 Ed25519 签名。
     *
     * @param encoded Base64URL 编码签名
     * @return 64 字节原始签名字节数组；格式或长度非法时返回 null
     */
    fun parseEd25519Signature(encoded: String?): ByteArray? =
        decodeFixedLengthBase64Url(encoded, ED25519_SIGNATURE_BYTES)

    /**
     * 使用 Ed25519 公钥验证消息字节流的签名是否有效。
     *
     * @param publicKey 32 字节原始 Ed25519 公钥
     * @param message 被签名的原始消息字节流
     * @param signature 64 字节原始 Ed25519 签名
     * @return 验签通过返回 true
     */
    fun verifyEd25519Signature(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != CURVE25519_KEY_BYTES || signature.size != ED25519_SIGNATURE_BYTES) {
            return false
        }
        return Ed25519.verify(signature, 0, publicKey, 0, message, 0, message.size)
    }

    /**
     * 解码通用 Base64URL 字符串并校验不包含空白或控制字符。
     *
     * @param encoded Base64URL 字符串
     * @return 解码后的字节数组；非法时返回 null
     */
    fun decodeBase64Url(encoded: String?): ByteArray? {
        val value = encoded?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.any { it.isWhitespace() || it.isISOControl() }) {
            return null
        }
        return try {
            EncodingSupport.decodeBase64Url(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * 生成服务端临时 X25519 密钥对，派生 AES-256-GCM 密钥并加密注册挑战载荷（输出 Base64URL 密文）。
     *
     * @param clientEphemeralPubKey 客户端临时 X25519 公钥（32 字节原始字节）
     * @param plaintext 待加密的挑战明文字节
     * @return 包含服务端临时公钥、随机 12 字节 Nonce 及 Base64URL 密文的结果；共享秘密全零时返回 null
     */
    fun encryptChallenge(
        clientEphemeralPubKey: ByteArray,
        plaintext: ByteArray
    ): EncryptedChallengePayload? {
        val encrypted = encryptPayload(clientEphemeralPubKey, plaintext) ?: return null
        return EncryptedChallengePayload(
            serverPubKey = encrypted.serverPubKey,
            nonce = encrypted.nonce,
            ciphertext = EncodingSupport.encodeBase64Url(encrypted.ciphertext)
        )
    }

    /**
     * 生成服务端临时 X25519 密钥对，派生 AES-256-GCM 密钥并加密任意明文字节流。
     *
     * @param clientEphemeralPubKey 客户端临时 X25519 公钥（32 字节原始字节）
     * @param plaintext 待加密的明文字节流
     * @return 包含服务端临时公钥、随机 12 字节 Nonce 及原始密文字节的结果；共享秘密全零时返回 null
     */
    fun encryptPayload(
        clientEphemeralPubKey: ByteArray,
        plaintext: ByteArray
    ): EncryptedBytesPayload? {
        val clientPubParams = try {
            X25519PublicKeyParameters(clientEphemeralPubKey, 0)
        } catch (_: IllegalArgumentException) {
            return null
        }

        val serverPriv = X25519PrivateKeyParameters(secureRandom)
        val serverPubBytes = serverPriv.generatePublicKey().encoded
        val agreement = X25519Agreement().apply { init(serverPriv) }
        val sharedSecret = ByteArray(agreement.agreementSize)
        val aesKeyBytes = ByteArray(AES_KEY_BYTES)

        return try {
            agreement.calculateAgreement(clientPubParams, sharedSecret, 0)
            if (sharedSecret.all { it == 0.toByte() }) {
                return null
            }

            val salt = ByteArray(clientEphemeralPubKey.size + serverPubBytes.size).apply {
                System.arraycopy(clientEphemeralPubKey, 0, this, 0, clientEphemeralPubKey.size)
                System.arraycopy(serverPubBytes, 0, this, clientEphemeralPubKey.size, serverPubBytes.size)
            }
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(HKDFParameters(sharedSecret, salt, HKDF_INFO))
            hkdf.generateBytes(aesKeyBytes, 0, aesKeyBytes.size)

            val nonce = ByteArray(GCM_NONCE_BYTES).also(secureRandom::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(aesKeyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, nonce)
            )
            val encrypted = cipher.doFinal(plaintext)

            EncryptedBytesPayload(
                serverPubKey = EncodingSupport.encodeBase64Url(serverPubBytes),
                nonce = EncodingSupport.encodeBase64Url(nonce),
                ciphertext = encrypted
            )
        } finally {
            sharedSecret.fill(0)
            aesKeyBytes.fill(0)
        }
    }

    private fun decodeFixedLengthBase64Url(encoded: String?, expectedBytes: Int): ByteArray? =
        decodeBase64Url(encoded)?.takeIf { it.size == expectedBytes }
}
