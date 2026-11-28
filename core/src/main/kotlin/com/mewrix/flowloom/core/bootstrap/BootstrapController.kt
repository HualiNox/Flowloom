package com.mewrix.flowloom.core.bootstrap

import com.mewrix.flowloom.core.auth.AuthService
import com.mewrix.flowloom.core.auth.SessionCookieManager
import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.bootstrap.dto.request.AdminAccountRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.ConfirmBootstrapResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.GetStatusResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/bootstrap")
class BootstrapController(
    private val apiResponseFactory: ApiResponseFactory,
    private val bootstrapService: BootstrapService,
    private val authService: AuthService,
    private val sessionCookieManager: SessionCookieManager
) {

    /**
     * 获取引导状态的内存快照，不读取文件。
     */
    @GetMapping("/status")
    fun getBootstrapStatus(): ApiResponse<GetStatusResponse> =
        apiResponseFactory.success(bootstrapService.snapshot())

    /**
     * 向导的最后一步：重置管理员账号，并把引导期间的草稿写入文件。
     * 密码修改成功就代表引导完成，所有会话失效，当前 Cookie 被清除，需用新凭据重新登录。
     */
    @PostMapping("/confirm")
    fun confirm(
        @RequestBody body: AdminAccountRequest,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<ConfirmBootstrapResponse>> {
        val result = authService.confirmBootstrap(
            ResetAdminAccountRequest(body.username, body.oldPassword, body.newPassword, body.confirmPassword)
        )
        if (result.errorCode == CommonErrorCode.OK) {
            sessionCookieManager.clear(response)
        }
        return ResponseEntity.status(statusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
    }

    /**
     * 业务码对应的 HTTP 状态：阶段冲突 409，已初始化 403，写入失败 500，其余校验错误 400
     */
    private fun statusOf(errorCode: ErrorCode): HttpStatus =
        when (errorCode) {
            CommonErrorCode.OK -> HttpStatus.OK
            BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED -> HttpStatus.FORBIDDEN
            BootstrapErrorCode.STEP_NOT_READY,
            BootstrapErrorCode.BOOTSTRAP_CONFIRMING,
            BootstrapErrorCode.BOOTSTRAP_INCOMPLETE -> HttpStatus.CONFLICT

            BootstrapErrorCode.CONFIRM_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR
            else -> HttpStatus.BAD_REQUEST
        }
}
