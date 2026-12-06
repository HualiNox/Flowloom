package com.mewrix.flowloom.core.execution.host

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 工作流内置宿主能力（HTTP / 通知 / KV / 密钥库 / Agent 查询）安全与配额配置。
 */
@ConfigurationProperties(prefix = "flowloom.execution.host")
data class WorkflowHostProperties(
    val http: HttpHostProperties = HttpHostProperties(),
    val notify: NotifyHostProperties = NotifyHostProperties(),
    val kv: KvHostProperties = KvHostProperties(),
    val secrets: SecretsHostProperties = SecretsHostProperties(),
    val agents: AgentsHostProperties = AgentsHostProperties()
) {
    /**
     * HTTP 宿主能力配置。
     *
     * @property enabled 是否启用 `http` 能力
     * @property defaultTimeoutMs 默认单次请求超时时间（毫秒）
     * @property maxTimeoutMs 脚本可申请的最大单次请求超时（毫秒）
     * @property maxResponseBytes 响应体最大读取字节数
     * @property maxRedirects 最大重定向跟随次数（每跳均执行 SSRF 校验）
     * @property allowPrivateAddresses 是否允许访问私网/回环/链路本地地址（默认禁用以防 SSRF）
     * @property allowedDomains 可选域名白名单（空列表表示允许任意公网域名；非空时仅允许精确匹配或子域名匹配）
     * @property userAgent 默认 User-Agent 头
     */
    data class HttpHostProperties(
        val enabled: Boolean = true,
        val defaultTimeoutMs: Long = 10_000L,
        val maxTimeoutMs: Long = 30_000L,
        val maxResponseBytes: Int = 524_288,
        val maxRedirects: Int = 3,
        val allowPrivateAddresses: Boolean = false,
        val allowedDomains: List<String> = emptyList(),
        val userAgent: String = "Flowloom-Workflow/1.0"
    )

    /**
     * 通知与 Webhook 宿主能力配置。
     *
     * @property enabled 是否启用 `notify` 能力
     * @property channels 服务端预配置的命名通知渠道映射（渠道名 -> Webhook URL）
     */
    data class NotifyHostProperties(
        val enabled: Boolean = true,
        val channels: Map<String, String> = emptyMap()
    )

    /**
     * 持久化键值存储配置。
     *
     * @property enabled 是否启用 `kv` 能力
     * @property maxKeysPerWorkflow 单个工作流允许保存的最大键数量
     * @property maxValueBytes 单个键值的最大 JSON 字节长度
     */
    data class KvHostProperties(
        val enabled: Boolean = true,
        val maxKeysPerWorkflow: Int = 200,
        val maxValueBytes: Int = 65_536
    )

    /**
     * 工作流加密密钥库配置。
     *
     * @property enabled 是否启用 `secrets` 能力
     * @property maxSecrets 最大密钥条目数量
     * @property maxValueBytes 单个密钥明文最大 UTF-8 字节数
     */
    data class SecretsHostProperties(
        val enabled: Boolean = true,
        val maxSecrets: Int = 200,
        val maxValueBytes: Int = 16_384
    )

    /**
     * Agent 设备查询宿主能力配置。
     *
     * @property enabled 是否启用 `agents` 能力
     */
    data class AgentsHostProperties(
        val enabled: Boolean = true
    )
}
