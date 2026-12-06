package com.mewrix.flowloom.core.auth

/**
 * 标记免管理员登录会话校验的公开 MVC 接口或控制器。
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class PublicEndpoint
