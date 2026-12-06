package com.mewrix.flowloom.core.auth

import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.auth.dto.response.AdminAccountResponse
import com.mewrix.flowloom.core.bootstrap.BootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.response.ConfirmBootstrapResponse
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.user.AdminAvatar
import com.mewrix.flowloom.core.user.UserService
import org.springframework.stereotype.Service

@Service
class AuthService(
    private val userService: UserService,
    private val sessionService: SessionService,
    private val bootstrapService: BootstrapService
) {
    /**
     * 登录、确认引导和凭据重置共用同一把锁，避免旧密码通过校验后签发新会话。
     * 凭据始终只来自 admin.json，引导期间和引导完成后的登录没有区别。
     */
    @Synchronized
    fun login(username: String, password: String, previousSessionId: String?): String? {
        if (!userService.authenticate(username, password)) {
            return null
        }
        previousSessionId?.let(sessionService::removeSession)
        return sessionService.createSession()
    }

    /** 读取当前管理员账户的基础信息（用户名与头像状态）。 */
    @Synchronized
    fun getAdminAccount(): AdminAccountResponse {
        val avatarVersion = userService.getAdminAvatarVersion()
        return AdminAccountResponse(
            username = userService.getAdminUsername(),
            hasAvatar = avatarVersion != null,
            avatarVersion = avatarVersion
        )
    }

    /** 读取当前管理员头像二进制内容；未设置时返回 null。 */
    @Synchronized
    fun getAdminAvatar(): AdminAvatar? = userService.getAdminAvatar()

    /** 校验并更新管理员头像，成功后返回最新账户基础信息。 */
    @Synchronized
    fun updateAdminAvatar(rawBytes: ByteArray): Result<AdminAccountResponse> {
        val updated = userService.updateAdminAvatar(rawBytes)
        if (updated.errorCode != CommonErrorCode.OK) {
            return Result.error(updated.errorCode, *updated.args)
        }
        val version = checkNotNull(updated.data)
        return Result.success(
            AdminAccountResponse(
                username = userService.getAdminUsername(),
                hasAvatar = true,
                avatarVersion = version
            )
        )
    }

    /** 移除当前管理员自定义头像，返回最新账户基础信息。 */
    @Synchronized
    fun deleteAdminAvatar(): AdminAccountResponse {
        userService.deleteAdminAvatar()
        return AdminAccountResponse(
            username = userService.getAdminUsername(),
            hasAvatar = false,
            avatarVersion = null
        )
    }

    /**
     * 确认引导：重置管理员账号，并把引导期间的草稿写入文件。
     * 成功后密码已变，所有会话失效，需用新凭据重新登录。
     */
    @Synchronized
    fun confirmBootstrap(request: ResetAdminAccountRequest): Result<ConfirmBootstrapResponse> {
        val result = bootstrapService.confirm(request)
        if (result.errorCode == CommonErrorCode.OK) {
            sessionService.removeAllSessions()
        }
        return result
    }

    /**
     * 引导完成后的管理员账号重置，成功后所有会话失效。
     * 是否已完成引导由 BootstrapFilter 保证，这里不再检查。
     */
    @Synchronized
    fun resetAdminAccount(request: ResetAdminAccountRequest): Result<Unit> {
        val result = userService.resetAdminAccount(request)
        if (result.errorCode == CommonErrorCode.OK) {
            sessionService.removeAllSessions()
        }
        return result
    }
}
