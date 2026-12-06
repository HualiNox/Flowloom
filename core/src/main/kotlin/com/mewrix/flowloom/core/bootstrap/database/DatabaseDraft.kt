package com.mewrix.flowloom.core.bootstrap.database

import com.mewrix.flowloom.core.database.DatabaseConfig
import com.mewrix.flowloom.core.database.DatabaseSslMode
import com.mewrix.flowloom.core.database.DatabaseType

/**
 * 引导期间暂存在内存中的数据库配置草稿。
 * 遵循 [com.mewrix.flowloom.core.bootstrap.step.SetupStep] 约定，密码在进入草稿时即已通过信封加密通道加密，
 * 不在草稿中保留任何明文凭据；同时生成随机的 [passwordPlaceholder] 供状态接口回填表单，
 * 使前端回退到数据库配置页重新测试或保存时无需强制重输密码。
 *
 * @property type 数据库类型
 * @property host 数据库主机地址；嵌入式数据库为空串
 * @property port 数据库端口号；嵌入式数据库为 null
 * @property database 目标数据库名称或 SQLite 文件路径
 * @property schema 目标 Schema 名称；不支持 Schema 时为 null
 * @property username 数据库用户名；无需认证时为空串
 * @property encryptedPassword 经加密通道加密后的密码密文；无需认证时为空串
 * @property passwordPlaceholder 供状态摘要展示与回传识别的随机占位密码；无需认证时为空串
 * @property sslMode SSL/TLS 连接模式；不支持时为 null
 * @property createIfMissing 引导确认阶段若目标数据库/文件不存在是否自动创建
 */
data class DatabaseDraft(
    val type: DatabaseType,
    val host: String,
    val port: Int?,
    val database: String,
    val schema: String?,
    val username: String,
    val encryptedPassword: String,
    val passwordPlaceholder: String,
    val sslMode: DatabaseSslMode?,
    val createIfMissing: Boolean = false
) {
    /**
     * 生成供状态快照接口返回的脱敏摘要（使用随机占位密码替代真实凭据）。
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
            password = passwordPlaceholder,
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

    /**
     * 返回脱敏后的草稿描述，隐藏加密密文与占位令牌。
     *
     * @return 脱敏后的字符串表示
     */
    override fun toString(): String =
        "DatabaseDraft(type=$type, host=$host, port=$port, database=$database, schema=$schema, " +
                "username=$username, encryptedPassword=***, passwordPlaceholder=***, " +
                "sslMode=$sslMode, createIfMissing=$createIfMissing)"
}

/**
 * 引导状态快照中展示的数据库草稿脱敏摘要。
 * 其中 [password] 为当前草稿绑定的随机占位密码，不泄露真实密码或密文，
 * 前端回填后可直接用于连接测试或再次保存而无需重新输入原密码。
 *
 * @property type 数据库类型
 * @property host 数据库主机地址；嵌入式数据库为空串
 * @property port 数据库端口号；嵌入式数据库为 null
 * @property database 目标数据库名称或 SQLite 文件路径
 * @property schema 目标 Schema 名称；不支持 Schema 时为 null
 * @property username 数据库用户名；无需认证时为空串
 * @property password 随机占位密码；无需认证时为空串
 * @property sslMode SSL/TLS 连接模式；不支持时为 null
 * @property createIfMissing 引导确认阶段若目标数据库/文件不存在是否自动创建
 */
data class DatabaseDraftSummary(
    val type: DatabaseType,
    val host: String,
    val port: Int?,
    val database: String,
    val schema: String?,
    val username: String,
    val password: String,
    val sslMode: DatabaseSslMode?,
    val createIfMissing: Boolean
) {
    /**
     * 返回脱敏后的摘要描述，隐藏占位密码。
     *
     * @return 脱敏后的字符串表示
     */
    override fun toString(): String =
        "DatabaseDraftSummary(type=$type, host=$host, port=$port, database=$database, schema=$schema, " +
                "username=$username, password=***, sslMode=$sslMode, createIfMissing=$createIfMissing)"
}
