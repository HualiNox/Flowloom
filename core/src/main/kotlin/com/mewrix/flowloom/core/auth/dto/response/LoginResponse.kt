package com.mewrix.flowloom.core.auth.dto.response

/**
 * 登录成功响应载荷。
 * 同时通过 `Set-Cookie`（兼容同源部署）与响应体 `token`（供跨域 Bearer Token 客户端保存）下发会话令牌。
 */
data class LoginResponse(
    val token: String
)
