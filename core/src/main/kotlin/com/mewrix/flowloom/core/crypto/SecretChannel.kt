package com.mewrix.flowloom.core.crypto

/**
 * 持久化加密通道接口，封装了通道专属数据密钥（DEK）以及通道隔离的 AAD 认证语义。
 * 调用方通过 [SecretChannelManager.getChannel] 申请获取实例，无需感知主密钥或底层算法细节。
 */
interface SecretChannel {
    /** 当前通道对应的规格定义 */
    val spec: SecretChannelSpec

    /**
     * 加密原始明文字节数组，自动绑定当前通道标识。
     *
     * @param plaintext 待加密的明文字节数组
     * @param context 可选的业务上下文标识（例如记录 ID 或字段名），解密时需传入相同值
     * @return 带版本与完整性认证标签的密文字节数组
     * @throws CryptoException 加密过程失败时抛出
     */
    fun encrypt(plaintext: ByteArray, context: String? = null): ByteArray

    /**
     * 解密并校验密文字节数组。
     *
     * @param ciphertext 通过 [encrypt] 生成的密文字节数组
     * @param context 可选的业务上下文标识，必须与加密时传入的一致
     * @return 解密后的明文字节数组
     * @throws CryptoException 密文损坏、被篡改、通道不匹配或上下文不匹配时抛出
     */
    fun decrypt(ciphertext: ByteArray, context: String? = null): ByteArray

    /**
     * 加密 UTF-8 明文字符串，并编码为带版本前缀的文本密文（如 `v1:<base64>`），
     * 便于直接保存在 JSON 或数据库文本字段中。
     *
     * @param plaintext 待加密的明文字符串
     * @param context 可选的业务上下文标识，解密时需传入相同值
     * @return 带版本前缀的 Base64 密文字符串
     * @throws CryptoException 加密过程失败时抛出
     */
    fun encryptText(plaintext: String, context: String? = null): String

    /**
     * 解码并解密带版本前缀的文本密文。
     *
     * @param ciphertext 通过 [encryptText] 生成的密文字符串
     * @param context 可选的业务上下文标识，必须与加密时传入的一致
     * @return 解密后的 UTF-8 明文字符串
     * @throws CryptoException 文本格式非法、Base64 无效、密文被篡改或上下文不匹配时抛出
     */
    fun decryptText(ciphertext: String, context: String? = null): String
}
