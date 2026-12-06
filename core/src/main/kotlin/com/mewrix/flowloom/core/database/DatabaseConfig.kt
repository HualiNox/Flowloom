package com.mewrix.flowloom.core.database

/**
 * 运行期建立数据库连接所使用的完整连接规格（含临时明文密码）。
 * 仅在连通性探测、执行迁移及初始化连接池时短暂持有，禁止直接序列化落盘；
 * 重写 [toString] 以避免日志输出泄露密码。
 *
 * @property type 数据库类型
 * @property host 数据库主机地址；嵌入式数据库为空串
 * @property port 数据库端口号；嵌入式数据库为 null
 * @property database 目标数据库名称或 SQLite 文件路径
 * @property schema 目标 Schema 名称；不支持 Schema 时为 null
 * @property username 数据库登录用户名；无需认证的嵌入式数据库为空串
 * @property password 数据库登录明文密码；无需认证的嵌入式数据库为空串
 * @property sslMode SSL/TLS 连接模式；不支持网络传输加密时为 null
 * @property createIfMissing 目标数据库/文件不存在时是否允许在引导确认阶段自动创建
 */
class DatabaseConnectionSpec(
    val type: DatabaseType,
    val host: String = "",
    val port: Int? = null,
    val database: String,
    val schema: String? = null,
    val username: String = "",
    val password: String = "",
    val sslMode: DatabaseSslMode? = null,
    val createIfMissing: Boolean = false
) {
    /**
     * 基于当前连接规格替换目标数据库名称，用于连接维护库执行探测或建库。
     *
     * @param targetDatabase 替换后的数据库名称
     * @return 新的 [DatabaseConnectionSpec] 实例
     */
    fun withDatabase(targetDatabase: String): DatabaseConnectionSpec =
        DatabaseConnectionSpec(
            type = type,
            host = host,
            port = port,
            database = targetDatabase,
            schema = schema,
            username = username,
            password = password,
            sslMode = sslMode,
            createIfMissing = false
        )

    /**
     * 返回脱敏后的连接规格描述，隐藏明文密码。
     *
     * @return 脱敏后的字符串表示
     */
    override fun toString(): String =
        "DatabaseConnectionSpec(type=$type, host=$host, port=$port, database=$database, " +
                "schema=$schema, username=$username, password=***, sslMode=$sslMode, createIfMissing=$createIfMissing)"
}

/**
 * 持久化保存的数据库配置，密码通过信封加密通道加密后保存在 [encryptedPassword] 中，
 * 不包含任何明文凭据。
 *
 * @property type 数据库类型
 * @property host 数据库主机地址；嵌入式数据库为空串
 * @property port 数据库端口号；嵌入式数据库为 null
 * @property database 目标数据库名称或 SQLite 文件路径
 * @property schema 目标 Schema 名称；不支持 Schema 时为 null
 * @property username 数据库登录用户名；无需认证时为空串
 * @property encryptedPassword 经加密通道加密后的密码密文；无需认证时为空串
 * @property sslMode SSL/TLS 连接模式；不支持网络传输加密时为 null
 */
data class DatabaseConfig(
    val type: DatabaseType,
    val host: String = "",
    val port: Int? = null,
    val database: String,
    val schema: String? = null,
    val username: String = "",
    val encryptedPassword: String = "",
    val sslMode: DatabaseSslMode? = null
) {
    /**
     * 结合解密后的明文密码构造运行期连接规格。
     *
     * @param plainPassword 解密得到的数据库明文密码
     * @param createIfMissing 目标数据库不存在时是否允许自动创建
     * @return 运行期 [DatabaseConnectionSpec]
     */
    fun toConnectionSpec(
        plainPassword: String = "",
        createIfMissing: Boolean = false
    ): DatabaseConnectionSpec =
        DatabaseConnectionSpec(
            type = type,
            host = host,
            port = port,
            database = database,
            schema = schema,
            username = username,
            password = plainPassword,
            sslMode = sslMode,
            createIfMissing = createIfMissing
        )
}
