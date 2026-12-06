package com.mewrix.flowloom.core.crypto

/**
 * 加密通道规格定义，描述每个持久化密钥通道的唯一标识与密钥存储路径。
 *
 * 每个枚举项对应一条独立的信封加密通道，用于将通道标识（可作为 AAD 上下文绑定）
 * 与其被主密钥包裹后的数据密钥（DEK）落盘路径集中管理。
 *
 * @property id 通道唯一标识，用于日志标识、通道索引以及密钥包裹时的上下文绑定
 * @property keyPath 通道密钥相对于存储根目录的持久化路径（例如 `secrets/channels/database.key`）
 */
enum class SecretChannelSpec(
    val id: String,
    val keyPath: String
) {
    /** 持久化数据库配置（连接密码等凭据）的加密通道 */
    DATABASE("database", "secrets/channels/database.key"),

    /** 持久化工作流脚本密钥库（API Token、Webhook 密钥等）的加密通道 */
    WORKFLOW_SECRETS("workflow-secrets", "secrets/channels/workflow-secrets.key");
}
