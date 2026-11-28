package com.mewrix.flowloom.core.user

/**
 * 管理员凭据与首次启动初始密码的持久化抽象。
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
}
