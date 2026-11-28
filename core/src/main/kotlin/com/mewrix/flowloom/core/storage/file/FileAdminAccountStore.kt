package com.mewrix.flowloom.core.storage.file

import com.mewrix.flowloom.core.user.AdminAccountStore
import com.mewrix.flowloom.core.user.User
import org.springframework.stereotype.Component

/**
 * 基于本地文件的 [AdminAccountStore] 实现：
 * - 管理员凭据保存在 security/admin.json（仅所有者可读写）
 * - 首次启动的初始密码保存在 secrets/initialAdminPassword（仅所有者可读写）
 */
@Component
class FileAdminAccountStore(
    private val fileService: FileService
) : AdminAccountStore {
    companion object {
        private const val ADMIN_JSON_PATH = "security/admin.json"
        private const val INITIAL_PASSWORD_PATH = "secrets/initialAdminPassword"
    }

    override fun exists(): Boolean = fileService.exists(ADMIN_JSON_PATH)

    override fun load(): User? = fileService.loadFromJson<User>(ADMIN_JSON_PATH)

    override fun save(user: User) {
        fileService.saveToJson(ADMIN_JSON_PATH, user, ownerOnlyAccess = true)
    }

    override fun saveInitialPassword(password: String): String {
        fileService.saveToText(INITIAL_PASSWORD_PATH, "$password\n", ownerOnlyAccess = true)
        return fileService.describeLocation(INITIAL_PASSWORD_PATH)
    }

    override fun deleteInitialPassword() {
        fileService.delete(INITIAL_PASSWORD_PATH)
    }
}
