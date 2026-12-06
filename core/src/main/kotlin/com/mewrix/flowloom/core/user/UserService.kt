package com.mewrix.flowloom.core.user

import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.crypto.PasswordHasher
import com.mewrix.flowloom.core.storage.StorageException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.security.SecureRandom

/** 刚创建好的管理员账户信息，用于在终端提示用户去哪里取密码 */
data class CreatedAdminAccount(
    val username: String,
    /** 初始密码明文存放位置的描述（如绝对路径） */
    val passwordLocation: String
)

/**
 * 管理员账户服务：首次启动创建初始账户，
 * 确认引导和之后的重置都更新同一个账户记录，登录也只校验它。
 */
@Service
class UserService(
    private val adminAccountStore: AdminAccountStore,
    private val passwordHasher: PasswordHasher,
    private val avatarImageProcessor: AvatarImageProcessor
) {
    companion object {
        private const val ADMIN_USERNAME = "admin"
        private const val INITIAL_PASSWORD_BYTES = 24
        private const val MIN_USERNAME_LENGTH = 3
        private const val MAX_USERNAME_LENGTH = 32
        private const val MIN_PASSWORD_LENGTH = 6
        private const val MAX_PASSWORD_LENGTH = 128
    }

    private val log = LoggerFactory.getLogger(UserService::class.java)
    private val secureRandom = SecureRandom()

    /**
     * 如果管理员账户尚未存在，就创建初始 admin 账户：
     * 1. 生成随机初始密码
     * 2. 通过 [AdminAccountStore.saveInitialPassword] 安全保存初始明文密码
     * 3. 把密码的 Argon2id 哈希通过 [AdminAccountStore.save] 持久化（不保存明文）
     *
     * 先保存初始密码、后写入账户：如果中途失败，账户还不存在，
     * 下次启动会重新生成密码并覆盖初始密码，不会出现“账户已存在但没人知道密码”的情况。
     *
     * @return 新建的账户信息；账户已存在、没有新建账户时返回 null
     */
    @Synchronized
    fun createAdminAccountIfMissing(): CreatedAdminAccount? {
        if (adminAccountStore.exists()) {
            return null
        }

        val initialPassword = generateInitialPassword()

        val passwordLocation = adminAccountStore.saveInitialPassword(initialPassword)
        adminAccountStore.save(
            User(
                username = ADMIN_USERNAME,
                password = passwordHasher.hashPassword(initialPassword)
            )
        )

        return CreatedAdminAccount(
            username = ADMIN_USERNAME,
            passwordLocation = passwordLocation
        )
    }

    /**
     * 校验重置请求（新凭据格式、当前密码、新旧密码不同），不写存储。
     * 确认引导时需要先校验、最后才写入，所以校验和写入是分开的。
     *
     * @return 成功时 data 为新密码的哈希，交给 [saveAdminAccount] 写入
     */
    fun verifyAdminReset(req: ResetAdminAccountRequest): Result<String> {
        if (req.confirmPassword != req.newPassword) {
            return Result.error(UserErrorCode.PASSWORDS_DO_NOT_MATCH)
        }

        if (req.username.trim() != req.username || req.username.any { it.isISOControl() }) {
            return Result.error(UserErrorCode.INVALID_USERNAME_CHARACTERS)
        }

        if (req.username.length !in MIN_USERNAME_LENGTH..MAX_USERNAME_LENGTH) {
            return Result.error(
                UserErrorCode.INVALID_USERNAME_LENGTH,
                MIN_USERNAME_LENGTH,
                MAX_USERNAME_LENGTH
            )
        }
        if (req.newPassword.length !in MIN_PASSWORD_LENGTH..MAX_PASSWORD_LENGTH) {
            return Result.error(
                UserErrorCode.INVALID_PASSWORD_LENGTH,
                MIN_PASSWORD_LENGTH,
                MAX_PASSWORD_LENGTH
            )
        }

        val admin = adminAccountStore.load()
        if (admin == null || !passwordHasher.matchesHash(req.oldPassword, admin.password)) {
            return Result.error(UserErrorCode.INVALID_OLD_PASSWORD)
        }
        if (req.oldPassword == req.newPassword) {
            return Result.error(UserErrorCode.PASSWORD_UNCHANGED)
        }
        return Result.success(passwordHasher.hashPassword(req.newPassword))
    }

    /**
     * 写入新的管理员凭据并标记重置完成（credentialsReset = true），随后清理初始密码。
     * 引导期间这一步写入成功，就代表引导完成。
     * 写入失败时抛出 [StorageException]，此时初始密码保留，仍可用旧凭据登录重试。
     *
     * @param passwordHash 由 [verifyAdminReset] 生成的新密码哈希
     */
    fun saveAdminAccount(username: String, passwordHash: String) {
        adminAccountStore.save(
            User(username = username, password = passwordHash, credentialsReset = true)
        )

        // 凭据已经更新，初始密码已经没有用；清理失败只记录日志，不影响结果。
        try {
            adminAccountStore.deleteInitialPassword()
        } catch (ex: StorageException) {
            log.warn("Could not remove the obsolete initial administrator password", ex)
        }
    }

    /**
     * 引导完成后的管理员账号重置：串行校验当前密码并写入新的用户名和密码哈希，
     * 确保并发请求依次校验最新凭据。引导期间的重置走 BootstrapService.confirm。
     */
    @Synchronized
    fun resetAdminAccount(req: ResetAdminAccountRequest): Result<Unit> {
        val verified = verifyAdminReset(req)
        if (verified.errorCode != CommonErrorCode.OK) {
            return Result.error(verified.errorCode, *verified.args)
        }
        saveAdminAccount(req.username, checkNotNull(verified.data))
        return Result.success()
    }

    /**
     * 读取当前已持久化的管理员用户名。
     *
     * @return 当前管理员用户名
     * @throws IllegalStateException 管理员账户尚未创建时抛出
     */
    fun getAdminUsername(): String =
        adminAccountStore.load()?.username
            ?: throw IllegalStateException("Admin account is not initialized")

    /** 读取当前管理员头像版本标识；未设置头像时返回 null。 */
    fun getAdminAvatarVersion(): String? = adminAccountStore.getAvatarVersion()

    /** 读取当前管理员头像二进制数据与版本；未设置头像时返回 null。 */
    fun getAdminAvatar(): AdminAvatar? = adminAccountStore.loadAvatar()

    /**
     * 校验并更新管理员头像，返回新的头像版本标识。
     */
    @Synchronized
    fun updateAdminAvatar(rawBytes: ByteArray): Result<String> {
        val processed = avatarImageProcessor.process(rawBytes)
        if (processed.errorCode != CommonErrorCode.OK) {
            return Result.error(processed.errorCode, *processed.args)
        }
        val version = adminAccountStore.saveAvatar(checkNotNull(processed.data))
        return Result.success(version)
    }

    /** 删除已设置的管理员头像。 */
    @Synchronized
    fun deleteAdminAvatar() {
        adminAccountStore.deleteAvatar()
    }

    /**
     * 管理员是否已经重置过初始凭据，即引导是否完成。
     * 账户不存在或缺少重置标记时返回 false。
     */
    fun adminCredentialsReset(): Boolean =
        adminAccountStore.load()?.credentialsReset == true

    /**
     * 校验用户名和密码是否匹配已保存的管理员账户。
     * 账户存在时，先执行 Argon2 校验，再比较用户名，避免因用户名不匹配而跳过哈希校验。
     */
    fun authenticate(username: String, password: String): Boolean {
        val admin = adminAccountStore.load() ?: return false
        val passwordMatches = passwordHasher.matchesHash(password, admin.password)
        return passwordMatches && username == admin.username
    }

    /**
     * 生成随机初始密码
     * 使用 Base64 URL 安全编码，去掉 padding，长度约为 32 个字符。
     *
     * @return 随机生成的初始密码
     */
    private fun generateInitialPassword(): String {
        val randomBytes = ByteArray(INITIAL_PASSWORD_BYTES)
        secureRandom.nextBytes(randomBytes)
        return EncodingSupport.encodeBase64Url(randomBytes)
    }
}
