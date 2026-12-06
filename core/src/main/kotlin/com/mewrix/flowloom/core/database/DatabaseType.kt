package com.mewrix.flowloom.core.database

/**
 * 数据库传输层 SSL/TLS 连接模式。
 *
 * @property jdbcValue 传递给底层 JDBC 驱动的 `sslmode` 参数值
 */
enum class DatabaseSslMode(
    val jdbcValue: String
) {
    /** 禁用 SSL，仅使用明文连接 */
    DISABLE("disable"),

    /** 优先尝试 SSL，服务端不支持时退回明文连接 */
    PREFER("prefer"),

    /** 强制启用 SSL 加密，但不校验证书主机名与 CA */
    REQUIRE("require"),

    /** 强制启用 SSL 并校验服务端证书链与受信任 CA */
    VERIFY_CA("verify-ca"),

    /** 强制启用 SSL、校验证书链并验证服务端主机名 */
    VERIFY_FULL("verify-full")
}

/**
 * Flowloom Core 当前支持的数据库类型目录，集中维护展示元数据、网络/凭据能力、
 * 默认端口、最低版本要求与 Flyway 迁移脚本目录。
 *
 * @property displayName 前端展示名称
 * @property defaultPort 默认服务端端口号；嵌入式数据库不使用端口时为 null
 * @property defaultSchema 默认 Schema 名称；不支持 Schema 概念时为 null
 * @property maintenanceDatabase 用于探测与自动建库的默认维护库名称；不支持时为 null
 * @property supportsNetwork 是否为需要主机地址、端口与网络传输配置的网络数据库
 * @property supportsCredentials 是否需要数据库用户名与密码认证
 * @property supportsSchema 是否支持显式配置 Schema
 * @property supportsCustomDatabase 是否支持由用户自定义目标数据库名称或文件路径
 * @property supportsCreateIfMissing 是否提供“目标库不存在时自动创建”的可选开关
 * @property minimumMajorVersion 要求达到的最低数据库主版本号
 * @property minimumMinorVersion 要求达到的最低数据库次版本号（与主版本相同时校验）
 * @property supportedSslModes 当前数据库类型支持的 SSL 连接模式列表
 * @property migrationLocation 对应的 Flyway 迁移脚本位置
 */
enum class DatabaseType(
    val displayName: String,
    val defaultPort: Int?,
    val defaultSchema: String?,
    val maintenanceDatabase: String?,
    val supportsNetwork: Boolean,
    val supportsCredentials: Boolean,
    val supportsSchema: Boolean,
    val supportsCustomDatabase: Boolean,
    val supportsCreateIfMissing: Boolean,
    val minimumMajorVersion: Int,
    val minimumMinorVersion: Int,
    val supportedSslModes: List<DatabaseSslMode>,
    val migrationLocation: String
) {
    /** PostgreSQL 关系型数据库 */
    POSTGRESQL(
        displayName = "PostgreSQL",
        defaultPort = 5432,
        defaultSchema = "public",
        maintenanceDatabase = "postgres",
        supportsNetwork = true,
        supportsCredentials = true,
        supportsSchema = true,
        supportsCustomDatabase = true,
        supportsCreateIfMissing = true,
        minimumMajorVersion = 14,
        minimumMinorVersion = 0,
        supportedSslModes = DatabaseSslMode.entries,
        migrationLocation = "classpath:db/migration/postgresql"
    ),

    /** SQLite 嵌入式文件型关系数据库（固定保存于 `{homeDir}/database/flowloom.db`，不提供自定义选项） */
    SQLITE(
        displayName = "SQLite",
        defaultPort = null,
        defaultSchema = null,
        maintenanceDatabase = null,
        supportsNetwork = false,
        supportsCredentials = false,
        supportsSchema = false,
        supportsCustomDatabase = false,
        supportsCreateIfMissing = false,
        minimumMajorVersion = 3,
        minimumMinorVersion = 38,
        supportedSslModes = emptyList(),
        migrationLocation = "classpath:db/migration/sqlite"
    )
}
