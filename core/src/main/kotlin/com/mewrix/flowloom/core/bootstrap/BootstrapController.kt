package com.mewrix.flowloom.core.bootstrap

import com.mewrix.flowloom.core.auth.AuthService
import com.mewrix.flowloom.core.auth.SessionCookieManager
import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.bootstrap.database.DatabaseBootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.request.AdminAccountRequest
import com.mewrix.flowloom.core.bootstrap.dto.request.DatabaseConfigRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.ConfirmBootstrapResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.DatabaseTestResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.GetStatusResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.SupportedDatabasesResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.http.ErrorCode
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 实例首次引导（Bootstrap）向导接口控制器。
 *
 * @param apiResponseFactory 统一响应包装工厂
 * @param bootstrapService 引导状态与步骤草稿管理服务
 * @param databaseBootstrapService 数据库引导配置与连通性测试服务
 * @param authService 管理员凭据重置与引导确认协调服务
 * @param sessionCookieManager 会话 Cookie 管理器
 */
@RestController
@RequestMapping("/api/v1/bootstrap")
class BootstrapController(
    private val apiResponseFactory: ApiResponseFactory,
    private val bootstrapService: BootstrapService,
    private val databaseBootstrapService: DatabaseBootstrapService,
    private val authService: AuthService,
    private val sessionCookieManager: SessionCookieManager
) {

    /**
     * 获取引导状态的内存快照，不读取文件。
     *
     * @return 引导状态响应
     */
    @GetMapping("/status")
    fun getBootstrapStatus(): ApiResponse<GetStatusResponse> =
        apiResponseFactory.success(bootstrapService.snapshot())

    /**
     * 获取当前系统支持的数据库类型列表及默认连接参数元数据，供前端渲染数据库配置表单。
     *
     * @return 受支持的数据库列表响应
     */
    @GetMapping("/databases")
    fun getSupportedDatabases(): ApiResponse<SupportedDatabasesResponse> =
        apiResponseFactory.success(databaseBootstrapService.supportedDatabases())

    /**
     * 测试数据库连接配置：依次校验连通性与版本、只读/读写与建表权限、空库检查与 Flyway 迁移预检。
     * 不保存草稿，也不会对目标数据库留下测试残留。
     *
     * @param body 数据库连接配置请求
     * @return 参数合法时返回分阶段测试结果（HTTP 200）；参数校验失败返回对应错误响应
     */
    @PostMapping("/database/test")
    fun testDatabaseConnection(
        @RequestBody body: DatabaseConfigRequest
    ): ResponseEntity<ApiResponse<DatabaseTestResponse>> {
        val result = databaseBootstrapService.testConnection(body)
        return ResponseEntity.status(statusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
    }

    /**
     * 校验并预检数据库配置后保存引导草稿（密码经信封加密后暂存内存，不落盘）。
     *
     * @param body 数据库连接配置请求
     * @return 成功时返回更新后的引导状态快照；参数校验失败、探测失败或阶段冲突时返回对应错误响应
     */
    @PutMapping("/database")
    fun saveDatabaseDraft(
        @RequestBody body: DatabaseConfigRequest
    ): ResponseEntity<ApiResponse<GetStatusResponse>> {
        val result = databaseBootstrapService.saveDraft(body)
        return ResponseEntity.status(statusOf(result.errorCode)).body(apiResponseFactory.fromResult(result))
    }

    /**
     * 向导的最后一步：重置管理员账号，并把引导期间的草稿写入文件。
     * 密码修改成功就代表引导完成，所有会话失效，当前 Cookie 被清除，需用新凭据重新登录。
     *
     * @param body 管理员重置凭据请求
     * @param response HTTP 响应对象，用于清除当前会话 Cookie
     * @return 引导确认结果响应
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
     * 业务码对应的 HTTP 状态：阶段冲突 409，已初始化 403，写入失败 500，其余校验或连接错误 400。
     *
     * @param errorCode 业务错误码
     * @return 对应的 HTTP 状态码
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
