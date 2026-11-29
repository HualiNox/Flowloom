package com.mewrix.flowloom.core.bootstrap.dto.request

/**
 * 实例访问 URL 配置与可达性测试请求。
 *
 * @property url 实例对外访问基础 URL（同时用于 Web 与 Agent 访问），如 `https://flowloom.example.com`
 */
data class InstanceConfigRequest(
    val url: String
)
