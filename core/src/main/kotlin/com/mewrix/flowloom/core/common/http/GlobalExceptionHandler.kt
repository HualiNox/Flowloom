package com.mewrix.flowloom.core.common.http

import com.mewrix.flowloom.core.user.AvatarImageProcessor
import com.mewrix.flowloom.core.user.UserErrorCode
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

/**
 * 全局异常处理器：统一兜底未捕获异常与框架层请求异常，
 * 在服务端记录日志，对外仅返回标准错误码，避免暴露内部错误详情。
 *
 * @param apiResponseFactory 统一响应包装工厂
 */
@RestControllerAdvice
class GlobalExceptionHandler(
    private val apiResponseFactory: ApiResponseFactory
) : ResponseEntityExceptionHandler() {
    private val log = LoggerFactory.getLogger(GlobalExceptionHandler::class.java)

    /**
     * 拦截超出 Tomcat/Spring 上传体积限制的请求，返回统一的头像体积超限错误码。
     */
    override fun handleMaxUploadSizeExceededException(
        ex: MaxUploadSizeExceededException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest
    ): ResponseEntity<Any>? {
        log.debug("Rejected oversized multipart upload: {}", ex.message)
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
            .headers(headers)
            .body(
                apiResponseFactory.error<Unit>(
                    UserErrorCode.AVATAR_TOO_LARGE,
                    AvatarImageProcessor.MAX_AVATAR_MB
                )
            )
    }

    /**
     * 统一收敛 Spring MVC 框架层异常（如参数绑定失败、JSON 解析失败、路由或方法不匹配等），
     * 保留原 HTTP 状态码，仅返回通用错误码。
     */
    override fun handleExceptionInternal(
        ex: Exception,
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest
    ): ResponseEntity<Any>? {
        if (statusCode.is5xxServerError) {
            log.error("Framework error while processing request ({})", statusCode.value(), ex)
        } else {
            log.debug("Rejected malformed or unmatched request ({}): {}", statusCode.value(), ex.message)
        }

        val errorCode = if (statusCode.is5xxServerError) {
            CommonErrorCode.INTERNAL_ERROR
        } else {
            CommonErrorCode.BAD_REQUEST
        }
        return ResponseEntity.status(statusCode)
            .headers(headers)
            .body(apiResponseFactory.error<Unit>(errorCode))
    }

    /**
     * 兜底处理业务层抛出的未捕获异常，仅记录服务端日志，对外返回 500 与通用错误码。
     *
     * @param ex 未捕获异常
     * @param request 当前 HTTP 请求
     * @return HTTP 500 通用错误响应
     */
    @ExceptionHandler(Exception::class)
    fun handleUnexpectedException(
        ex: Exception,
        request: HttpServletRequest
    ): ResponseEntity<ApiResponse<Unit>> {
        log.error("Unhandled exception during {} {}", request.method, request.requestURI, ex)
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(apiResponseFactory.error(CommonErrorCode.INTERNAL_ERROR))
    }
}
