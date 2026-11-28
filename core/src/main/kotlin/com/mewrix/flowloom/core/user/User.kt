package com.mewrix.flowloom.core.user

/** 保存在 security/admin.json 中的管理员账户，是登录凭据的唯一来源。 */
data class User(
    val username: String,
    /** 持久化时保存包含盐和参数的密码哈希。 */
    val password: String,
    /**
     * 管理员是否已经重置过初始凭据，同时也是引导完成的标记：
     * 首次启动时为 false（使用生成的初始密码），确认引导写入新凭据时变为 true。
     * 文件里缺少该字段时按 false 处理。
     */
    val credentialsReset: Boolean = false
)
