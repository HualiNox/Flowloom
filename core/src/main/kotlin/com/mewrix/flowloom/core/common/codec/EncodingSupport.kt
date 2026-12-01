package com.mewrix.flowloom.core.common.codec

import java.util.Base64
import java.util.HexFormat

/**
 * 通用编解码工具，提供线程安全的 Base64 与十六进制编解码器。
 */
object EncodingSupport {
    /** 标准 Base64 编码器（使用 `+`、`/` 字符集并保留末尾 `=` 填充） */
    val BASE64_ENCODER: Base64.Encoder = Base64.getEncoder()

    /** 标准 Base64 解码器 */
    val BASE64_DECODER: Base64.Decoder = Base64.getDecoder()

    /** URL 安全 Base64 编码器（使用 `-`、`_` 替代 `+`、`/`，并省略末尾 `=` 填充） */
    val BASE64_URL_ENCODER: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

    /** URL 安全 Base64 解码器 */
    val BASE64_URL_DECODER: Base64.Decoder = Base64.getUrlDecoder()

    /** 小写十六进制格式化器 */
    val HEX_FORMAT: HexFormat = HexFormat.of()

    /**
     * 使用标准 Base64 编码字节数组。
     *
     * @param bytes 原始字节数组
     * @return 标准 Base64 编码字符串
     */
    fun encodeBase64(bytes: ByteArray): String = BASE64_ENCODER.encodeToString(bytes)

    /**
     * 解码标准 Base64 字符串。
     *
     * @param encoded Base64 字符串
     * @return 解码后的字节数组
     * @throws IllegalArgumentException 输入不是合法 Base64 格式时抛出
     */
    fun decodeBase64(encoded: String): ByteArray = BASE64_DECODER.decode(encoded)

    /**
     * 使用 URL 安全且无填充的 Base64 编码字节数组。
     *
     * @param bytes 原始字节数组
     * @return Base64URL 编码字符串
     */
    fun encodeBase64Url(bytes: ByteArray): String = BASE64_URL_ENCODER.encodeToString(bytes)

    /**
     * 解码 URL 安全 Base64 字符串。
     *
     * @param encoded Base64URL 字符串
     * @return 解码后的字节数组
     * @throws IllegalArgumentException 输入不是合法 Base64URL 格式时抛出
     */
    fun decodeBase64Url(encoded: String): ByteArray = BASE64_URL_DECODER.decode(encoded)

    /**
     * 将字节数组编码为小写十六进制字符串。
     *
     * @param bytes 原始字节数组
     * @return 十六进制字符串
     */
    fun encodeHex(bytes: ByteArray): String = HEX_FORMAT.formatHex(bytes)

    /**
     * 将十六进制字符串解码为字节数组。
     *
     * @param encoded 十六进制字符串
     * @return 解码后的字节数组
     * @throws IllegalArgumentException 输入不是合法十六进制格式时抛出
     */
    fun decodeHex(encoded: String): ByteArray = HEX_FORMAT.parseHex(encoded)
}
