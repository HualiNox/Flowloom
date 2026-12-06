package com.mewrix.flowloom.core.auth

import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.auth.dto.response.AdminAccountResponse
import com.mewrix.flowloom.core.bootstrap.BootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.response.ConfirmBootstrapResponse
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.http.CommonErrorCode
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

    /** 读取当前管理员账户的基础信息（仅返回用户名）。 */
    @Synchronized
    fun getAdminAccount(): AdminAccountResponse =
        AdminAccountResponse(username = userService.getAdminUsername())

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
