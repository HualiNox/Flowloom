package com.mewrix.flowloom.core.storage.file

import com.mewrix.flowloom.core.user.AdminAccountStore
import com.mewrix.flowloom.core.user.AdminAvatar
import com.mewrix.flowloom.core.user.User
import org.springframework.stereotype.Component
import java.security.MessageDigest

/**
 * 基于本地文件的 [AdminAccountStore] 实现：
 * - 管理员凭据保存在 security/admin.json（仅所有者可读写）
 * - 首次启动的初始密码保存在 secrets/initialAdminPassword（仅所有者可读写）
 * - 管理员头像保存在 profile/avatar.png，版本号保存在 profile/avatar.version
 */
@Component
class FileAdminAccountStore(
    private val fileService: FileService
) : AdminAccountStore {
    companion object {
        private const val ADMIN_JSON_PATH = "security/admin.json"
        private const val INITIAL_PASSWORD_PATH = "secrets/initialAdminPassword"
        private const val AVATAR_PATH = "profile/avatar.png"
        private const val AVATAR_VERSION_PATH = "profile/avatar.version"
    }

    override fun exists(): Boolean = fileService.exists(ADMIN_JSON_PATH)

    override fun load(): User? = fileService.loadFromJson<User>(ADMIN_JSON_PATH)

    override fun save(user: User) {
        fileService.saveToJson(ADMIN_JSON_PATH, user, ownerOnlyAccess = true)
    }

    override fun saveInitialPassword(password: String): String {
        fileService.saveToText(INITIAL_PASSWORD_PATH, password, ownerOnlyAccess = true)
        return fileService.describeLocation(INITIAL_PASSWORD_PATH)
    }

    override fun deleteInitialPassword() {
        fileService.delete(INITIAL_PASSWORD_PATH)
    }

    override fun getAvatarVersion(): String? {
        if (!fileService.exists(AVATAR_PATH)) {
            return null
        }
        val recorded = fileService.loadText(AVATAR_VERSION_PATH)?.trim()?.takeIf { it.isNotEmpty() }
        if (recorded != null) {
            return recorded
        }
        val bytes = fileService.loadBytes(AVATAR_PATH) ?: return null
        val computed = computeVersion(bytes)
        fileService.saveToText(AVATAR_VERSION_PATH, computed)
        return computed
    }

    override fun loadAvatar(): AdminAvatar? {
        val bytes = fileService.loadBytes(AVATAR_PATH) ?: return null
        val version = fileService.loadText(AVATAR_VERSION_PATH)?.trim()?.takeIf { it.isNotEmpty() }
            ?: computeVersion(bytes).also { fileService.saveToText(AVATAR_VERSION_PATH, it) }
        return AdminAvatar(bytes = bytes, version = version)
    }

    override fun saveAvatar(bytes: ByteArray): String {
        val version = computeVersion(bytes)
        fileService.saveToBytes(AVATAR_PATH, bytes)
        fileService.saveToText(AVATAR_VERSION_PATH, version)
        return version
    }

    override fun deleteAvatar() {
        fileService.delete(AVATAR_PATH)
        fileService.delete(AVATAR_VERSION_PATH)
    }

    private fun computeVersion(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
