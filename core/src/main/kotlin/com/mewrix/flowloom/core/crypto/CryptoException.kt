package com.mewrix.flowloom.core.crypto

/**
 * 加解密、密钥校验或信封密钥解包失败时抛出的统一异常，避免底层安全库异常直接向上层扩散。
 *
 * @param message 异常描述信息
 * @param cause 触发当前异常的底层原因，可为 null
 */
class CryptoException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)
