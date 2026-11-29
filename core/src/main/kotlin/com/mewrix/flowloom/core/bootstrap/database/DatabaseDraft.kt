package com.mewrix.flowloom.core.bootstrap.database

import com.mewrix.flowloom.core.database.DatabaseConfig
import com.mewrix.flowloom.core.database.DatabaseSslMode
import com.mewrix.flowloom.core.database.DatabaseType

/**
 * 引导期间暂存在内存中的数据库配置草稿。
 * 遵循 [com.mewrix.flowloom.core.bootstrap.step.SetupStep] 约定，密码在进入草稿时即已通过信封加密通道加密，
 * 不在草稿中保留任何明文凭据。
 *
 * @property type 数据库类型
 * @property host 数据库主机地址
 * @property port 数据库端口号
 * @property database 目标数据库名称
 * @property schema 目标 Schema 名称
 * @property username 数据库用户名
 * @property encryptedPassword 经加密通道加密后的密码密文
 * @property sslMode SSL/TLS 连接模式
 * @property createIfMissing 引导确认阶段若目标数据库不存在是否自动创建
 */
data class DatabaseDraft(
    val type: DatabaseType,
    val host: String,
    val port: Int,
    val database: String,
    val schema: String,
    val username: String,
    val encryptedPassword: String,
    val sslMode: DatabaseSslMode,
    val createIfMissing: Boolean = false
) {
    /**
     * 生成供状态快照接口返回的脱敏摘要（不含任何密码字段）。
     *
     * @return 脱敏后的 [DatabaseDraftSummary]
     */
    fun toSummary(): DatabaseDraftSummary =
        DatabaseDraftSummary(
            type = type,
            host = host,
            port = port,
            database = database,
            schema = schema,
            username = username,
            sslMode = sslMode,
            createIfMissing = createIfMissing
        )

    /**
     * 转换为用于持久化落盘的 [DatabaseConfig]。
     *
     * @return 持久化实体 [DatabaseConfig]
     */
    fun toDatabaseConfig(): DatabaseConfig =
        DatabaseConfig(
            type = type,
            host = host,
            port = port,
            database = database,
            schema = schema,
            username = username,
            encryptedPassword = encryptedPassword,
            sslMode = sslMode
        )
}

/**
 * 引导状态快照中展示的数据库草稿脱敏摘要。
 *
 * @property type 数据库类型
 * @property host 数据库主机地址
 * @property port 数据库端口号
 * @property database 目标数据库名称
 * @property schema 目标 Schema 名称
 * @property username 数据库用户名
 * @property sslMode SSL/TLS 连接模式
 * @property createIfMissing 引导确认阶段若目标数据库不存在是否自动创建
 */
data class DatabaseDraftSummary(
    val type: DatabaseType,
    val host: String,
    val port: Int,
    val database: String,
    val schema: String,
    val username: String,
    val sslMode: DatabaseSslMode,
    val createIfMissing: Boolean
)
