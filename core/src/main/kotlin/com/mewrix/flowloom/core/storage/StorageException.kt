package com.mewrix.flowloom.core.storage

/**
 * 持久化读写或序列化失败时抛出的统一异常，避免底层 I/O 或序列化库异常向上层扩散。
 */
class StorageException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)
