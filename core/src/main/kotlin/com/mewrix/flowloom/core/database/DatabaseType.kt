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
 * Flowloom Core 当前支持的数据库类型目录，集中维护展示元数据、默认端口、
 * 最低主版本要求与 Flyway 迁移脚本目录。
 *
 * @property displayName 前端展示名称
 * @property defaultPort 默认服务端端口号
 * @property defaultSchema 默认 Schema 名称；不支持 Schema 概念时为 null
 * @property maintenanceDatabase 用于探测与自动建库的默认维护库名称；不支持时为 null
 * @property supportsSchema 是否支持显式配置 Schema
 * @property supportsCreateIfMissing 是否支持目标数据库不存在时自动创建
 * @property minimumMajorVersion 要求达到的最低数据库主版本号
 * @property supportedSslModes 当前数据库类型支持的 SSL 连接模式列表
 * @property migrationLocation 对应的 Flyway 迁移脚本位置
 */
enum class DatabaseType(
    val displayName: String,
    val defaultPort: Int,
    val defaultSchema: String?,
    val maintenanceDatabase: String?,
    val supportsSchema: Boolean,
    val supportsCreateIfMissing: Boolean,
    val minimumMajorVersion: Int,
    val supportedSslModes: List<DatabaseSslMode>,
    val migrationLocation: String
) {
    /** PostgreSQL 关系型数据库 */
    POSTGRESQL(
        displayName = "PostgreSQL",
        defaultPort = 5432,
        defaultSchema = "public",
        maintenanceDatabase = "postgres",
        supportsSchema = true,
        supportsCreateIfMissing = true,
        minimumMajorVersion = 14,
        supportedSslModes = DatabaseSslMode.entries,
        migrationLocation = "classpath:db/migration/postgresql"
    )
}
