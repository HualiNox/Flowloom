package com.mewrix.flowloom.core.user

/** 已保存的管理员头像二进制内容与版本摘要。 */
data class AdminAvatar(
    val bytes: ByteArray,
    val version: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdminAvatar) return false
        return version == other.version && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + version.hashCode()
        return result
    }
}

/**
 * 管理员凭据、头像与首次启动初始密码的持久化抽象。
 * 上层不感知具体存储方式、路径或底层异常。
 */
interface AdminAccountStore {
    /** 管理员凭据是否已存在 */
    fun exists(): Boolean

    /** 读取已保存的管理员账户；尚未创建时返回 null */
    fun load(): User?

    /** 保存管理员账户（存在时覆盖），失败时抛出 [com.mewrix.flowloom.core.storage.StorageException] */
    fun save(user: User)

    /**
     * 保存首次启动生成的明文初始密码（实现方应保证最小访问权限），
     * 返回用于提示用户获取密码的位置描述。
     */
    fun saveInitialPassword(password: String): String

    /**
     * 删除不再需要的明文初始密码；不存在时静默忽略。
     * 清理失败时抛出 [com.mewrix.flowloom.core.storage.StorageException]。
     */
    fun deleteInitialPassword()

    /** 读取当前管理员头像版本标识；未设置头像时返回 null。 */
    fun getAvatarVersion(): String?

    /** 读取当前管理员头像二进制内容与版本；未设置头像时返回 null。 */
    fun loadAvatar(): AdminAvatar?

    /** 保存管理员头像并返回新的版本标识。 */
    fun saveAvatar(bytes: ByteArray): String

    /** 删除管理员头像；未设置时静默忽略。 */
    fun deleteAvatar()
}
