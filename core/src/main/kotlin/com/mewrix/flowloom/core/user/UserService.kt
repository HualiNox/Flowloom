package com.mewrix.flowloom.core.user

import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.service.PasswordHasher
import com.mewrix.flowloom.core.storage.file.FileService
import com.mewrix.flowloom.core.storage.file.loadFromJson
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.io.IOException
import java.nio.file.Path
import java.security.SecureRandom
import java.util.Base64

/** 刚创建好的管理员账户信息，用于在终端提示用户去哪里取密码 */
data class CreatedAdminAccount(
    val username: String,
    /** 保存明文初始密码的文件的绝对路径 */
    val passwordFile: Path
)

/**
 * 管理员账户，唯一来源是 security/admin.json：首次启动创建初始账户，
 * 确认引导和之后的重置都改写同一个文件，登录也只校验它。
 */
@Service
class UserService(
    private val fileService: FileService,
    private val passwordHasher: PasswordHasher
) {
    companion object {
        private const val ADMIN_USERNAME = "admin"
        private const val ADMIN_JSON_PATH = "security/admin.json"
        private const val INITIAL_PASSWORD_PATH = "secrets/initialAdminPassword"
        private const val INITIAL_PASSWORD_BYTES = 24
        private const val MIN_USERNAME_LENGTH = 3
        private const val MAX_USERNAME_LENGTH = 32
        private const val MIN_PASSWORD_LENGTH = 6
        private const val MAX_PASSWORD_LENGTH = 128
    }

    private val log = LoggerFactory.getLogger(UserService::class.java)
    private val secureRandom = SecureRandom()

    /**
     * 如果 security/admin.json 不存在，就创建 admin 账户：
     * 1. 生成随机初始密码
     * 2. 明文写入 secrets/initialAdminPassword（在支持 POSIX 权限的文件系统上仅所有者可读写）
     * 3. 把密码的 Argon2id 哈希写入 security/admin.json（不保存明文）
     *
     * 先写密码文件、后写 admin.json：如果中途失败，admin.json 还不存在，
     * 下次启动会重新生成密码并覆盖密码文件，不会出现“账户已存在但没人知道密码”的情况。
     *
     * @return 新建的账户信息；admin.json 已存在、没有新建账户时返回 null
     */
    @Synchronized
    fun createAdminAccountIfMissing(): CreatedAdminAccount? {
        if (fileService.exists(ADMIN_JSON_PATH)) {
            return null
        }

        val initialPassword = generateInitialPassword()

        fileService.saveToText(INITIAL_PASSWORD_PATH, initialPassword + "\n", ownerOnlyAccess = true)
        fileService.saveToJson(
            ADMIN_JSON_PATH,
            User(
                username = ADMIN_USERNAME,
                password = passwordHasher.hashPassword(initialPassword)
            )
        )

        return CreatedAdminAccount(
            username = ADMIN_USERNAME,
            passwordFile = fileService.getAbsolutePath(INITIAL_PASSWORD_PATH)
        )
    }

    /**
     * 校验重置请求（新凭据格式、当前密码、新旧密码不同），不写文件。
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

        val admin = fileService.loadFromJson<User>(ADMIN_JSON_PATH)
        if (admin == null || !passwordHasher.matchesHash(req.oldPassword, admin.password)) {
            return Result.error(UserErrorCode.INVALID_OLD_PASSWORD)
        }
        if (req.oldPassword == req.newPassword) {
            return Result.error(UserErrorCode.PASSWORD_UNCHANGED)
        }
        return Result.success(passwordHasher.hashPassword(req.newPassword))
    }

    /**
     * 写入新的管理员凭据并标记重置完成（credentialsReset = true），随后清理初始密码文件。
     * 引导期间这一步写入成功，就代表引导完成。
     * 写入失败时抛出 IOException 或 JacksonException，此时初始密码文件保留，仍可用旧凭据登录重试。
     *
     * @param passwordHash 由 [verifyAdminReset] 生成的新密码哈希
     */
    fun saveAdminAccount(username: String, passwordHash: String) {
        fileService.saveToJson(
            ADMIN_JSON_PATH,
            User(username = username, password = passwordHash, credentialsReset = true)
        )

        // 凭据已经更新，初始密码文件已经没有用；清理失败只记录日志，不影响结果。
        try {
            fileService.delete(INITIAL_PASSWORD_PATH)
        } catch (ex: IOException) {
            log.warn("Could not remove the obsolete initial administrator password file", ex)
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
     * 管理员是否已经重置过初始凭据，即引导是否完成。
     * admin.json 不存在或缺少重置标记时返回 false。
     */
    fun adminCredentialsReset(): Boolean =
        fileService.loadFromJson<User>(ADMIN_JSON_PATH)?.credentialsReset == true

    /**
     * 校验用户名和密码是否匹配 admin.json 里的账户。
     * 账户文件存在时，先执行 Argon2 校验，再比较用户名，避免因用户名不匹配而跳过哈希校验。
     */
    fun authenticate(username: String, password: String): Boolean {
        val admin = fileService.loadFromJson<User>(ADMIN_JSON_PATH) ?: return false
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
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(randomBytes)
    }
}
