package com.mewrix.flowloom.core.auth

import com.mewrix.flowloom.core.auth.dto.request.LoginRequest
import com.mewrix.flowloom.core.auth.dto.request.ResetAdminAccountRequest
import com.mewrix.flowloom.core.auth.dto.response.AdminAccountResponse
import com.mewrix.flowloom.core.auth.dto.response.LoginResponse
import com.mewrix.flowloom.core.auth.dto.response.WsTicketResponse
import com.mewrix.flowloom.core.common.http.ApiResponse
import com.mewrix.flowloom.core.common.http.ApiResponseFactory
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authService: AuthService,
    private val sessionService: SessionService,
    private val sessionCookieManager: SessionCookieManager,
    private val apiResponseFactory: ApiResponseFactory
) {

    @PublicEndpoint
    @PostMapping("/login")
    fun login(
        @RequestBody body: LoginRequest,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<LoginResponse>> {
        val sessionId = authService.login(body.username, body.password, sessionCookieManager.resolveToken(request))
            ?: return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .cacheControl(CacheControl.noStore())
                .body(apiResponseFactory.error(AuthErrorCode.INVALID_CREDENTIALS))

        sessionCookieManager.write(response, sessionId)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(LoginResponse(token = sessionId)))
    }

    @PublicEndpoint
    @PostMapping("/logout")
    fun logout(request: HttpServletRequest, response: HttpServletResponse): ApiResponse<Nothing> {
        sessionCookieManager.resolveToken(request)?.let(sessionService::removeSession)
        sessionCookieManager.clear(response)
        return apiResponseFactory.success(null)
    }

    /**
     * 签发一次性短效 WebSocket 握手票据（供无法设置 Authorization 请求头的浏览器 WS 连接使用）。
     */
    @PostMapping("/ws-ticket")
    fun createWsTicket(request: HttpServletRequest): ResponseEntity<ApiResponse<WsTicketResponse>> {
        val sessionId = sessionCookieManager.resolveToken(request)
            ?: return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .cacheControl(CacheControl.noStore())
                .body(apiResponseFactory.error(AuthErrorCode.UNAUTHORIZED))

        val issued = sessionService.createWsTicket(sessionId)
            ?: return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .cacheControl(CacheControl.noStore())
                .body(apiResponseFactory.error(AuthErrorCode.UNAUTHORIZED))

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(WsTicketResponse(issued.ticket, issued.expiresInSeconds)))
    }

    /**
     * 获取当前管理员账户信息（受登录会话与引导完成状态保护，禁止缓存）。
     */
    @GetMapping("/account")
    fun getAdminAccount(): ResponseEntity<ApiResponse<AdminAccountResponse>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(authService.getAdminAccount()))

    /**
     * 读取当前管理员头像图片（PNG）。未设置头像时返回 404。
     */
    @GetMapping("/account/avatar")
    fun getAdminAvatar(): ResponseEntity<ByteArray> {
        val avatar = authService.getAdminAvatar()
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .cacheControl(CacheControl.noStore())
                .build()

        return ResponseEntity.ok()
            .contentType(MediaType.IMAGE_PNG)
            .cacheControl(CacheControl.noCache())
            .eTag("\"${avatar.version}\"")
            .header("X-Content-Type-Options", "nosniff")
            .body(avatar.bytes)
    }

    /**
     * 上传并更新当前管理员头像。
     */
    @PostMapping("/account/avatar", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun uploadAdminAvatar(
        @RequestParam("file") file: MultipartFile
    ): ResponseEntity<ApiResponse<AdminAccountResponse>> {
        val result = authService.updateAdminAvatar(file.bytes)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(apiResponseFactory.fromResult(result))
        }

        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }

    /**
     * 移除当前管理员自定义头像并恢复默认占位展示。
     */
    @DeleteMapping("/account/avatar")
    fun deleteAdminAvatar(): ResponseEntity<ApiResponse<AdminAccountResponse>> =
        ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.success(authService.deleteAdminAvatar()))

    /**
     * 更新已登录管理员的凭据。成功后撤销该管理员在所有客户端的会话，
     * 并清除当前客户端的会话 Cookie，使其使用新凭据重新登录。
     */
    @PostMapping("/account/reset")
    fun resetAdminAccount(
        @RequestBody body: ResetAdminAccountRequest,
        response: HttpServletResponse
    ): ResponseEntity<ApiResponse<Unit>> {
        val result = authService.resetAdminAccount(body)
        if (result.errorCode != CommonErrorCode.OK) {
            return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(apiResponseFactory.fromResult(result))
        }

        sessionCookieManager.clear(response)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(apiResponseFactory.fromResult(result))
    }
}
