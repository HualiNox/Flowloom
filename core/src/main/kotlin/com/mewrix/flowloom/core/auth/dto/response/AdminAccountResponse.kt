package com.mewrix.flowloom.core.auth.dto.response

/**
 * 当前管理员账户基础信息响应。
 *
 * @property username 当前管理员用户名
 * @property hasAvatar 是否已上传自定义头像
 * @property avatarVersion 头像内容版本摘要（用于前端缓存刷新），未设置头像时为 null
 */
data class AdminAccountResponse(
    val username: String,
    val hasAvatar: Boolean = false,
    val avatarVersion: String? = null
)
