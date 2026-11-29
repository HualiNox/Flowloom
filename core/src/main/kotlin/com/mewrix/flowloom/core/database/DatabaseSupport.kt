package com.mewrix.flowloom.core.database

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.configuration.FluentConfiguration
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import javax.sql.DataSource

/**
 * 内部使用的数据库参数校验、驱动 [DataSource] 构造与 Flyway 配置辅助工具。
 */
internal object DatabaseSupport {
    private val HOST_FORBIDDEN_CHAR_PATTERN = Regex("[\\s/?&#\\\\@\\p{Cntrl}]")
    private val DATABASE_NAME_PATTERN = Regex("^[a-zA-Z0-9_.-]{1,63}$")
    private val SCHEMA_NAME_PATTERN = Regex("^[a-zA-Z_][a-zA-Z0-9_$-]{0,62}$")

    /**
     * 校验主机地址格式是否合法，拒绝空白字符及常见 URL/参数分隔符。
     *
     * @param host 已去除首尾空白的主机名或 IP 地址
     * @return 合法返回 true，否则返回 false
     */
    fun isValidHost(host: String): Boolean =
        host.isNotEmpty() && !HOST_FORBIDDEN_CHAR_PATTERN.containsMatchIn(host)

    /**
     * 校验目标数据库名称格式是否合法。
     *
     * @param database 已去除首尾空白的数据库名称
     * @return 合法返回 true，否则返回 false
     */
    fun isValidDatabaseName(database: String): Boolean =
        DATABASE_NAME_PATTERN.matches(database)

    /**
     * 校验目标 Schema 名称格式是否合法。
     *
     * @param schema 已去除首尾空白的 Schema 名称
     * @return 合法返回 true，否则返回 false
     */
    fun isValidSchemaName(schema: String): Boolean =
        SCHEMA_NAME_PATTERN.matches(schema)

    /**
     * 对 SQL 标识符进行双引号转义，用于探测 SQL 中的 Schema 与临时表名拼接。
     *
     * @param identifier 已校验的 SQL 标识符
     * @return 双引号包裹后的安全 SQL 标识符
     */
    fun quoteIdentifier(identifier: String): String =
        "\"${identifier.replace("\"", "\"\"")}\""

    /**
     * 使用驱动原生结构化 [DataSource]（如 [PGSimpleDataSource]）分项构建非池化数据源，
     * 避免拼接 JDBC URL 字符串带来的参数注入或特殊字符转义风险。
     *
     * @param spec 数据库连接规格
     * @param connectTimeoutSeconds TCP 建连与登录超时（秒）
     * @param socketTimeoutSeconds 单次网络读写超时（秒）
     * @param includeCurrentSchema 是否在连接初始化时设置默认 Schema
     * @return 按字段配置完成的驱动 [DataSource]
     * @throws IllegalArgumentException 主机、端口、数据库名称或用户名为空/非法时抛出
     */
    fun buildDriverDataSource(
        spec: DatabaseConnectionSpec,
        connectTimeoutSeconds: Int = 5,
        socketTimeoutSeconds: Int = 10,
        includeCurrentSchema: Boolean = false
    ): DataSource {
        val host = spec.host.trim()
        val database = spec.database.trim()
        val username = spec.username.trim()
        val schema = spec.schema.trim()

        require(isValidHost(host)) { "Invalid database host" }
        require(spec.port in 1..65535) { "Database port must be between 1 and 65535" }
        require(isValidDatabaseName(database)) { "Invalid database name" }
        require(username.isNotEmpty()) { "Database username must not be blank" }
        if (includeCurrentSchema && spec.type.supportsSchema) {
            require(isValidSchemaName(schema)) { "Invalid database schema name" }
        }

        return when (spec.type) {
            DatabaseType.POSTGRESQL -> PGSimpleDataSource().apply {
                serverNames = arrayOf(host)
                portNumbers = intArrayOf(spec.port)
                databaseName = database
                user = username
                password = spec.password
                sslMode = spec.sslMode.jdbcValue
                loginTimeout = connectTimeoutSeconds
                connectTimeout = connectTimeoutSeconds
                socketTimeout = socketTimeoutSeconds
                applicationName = "flowloom-core"
                if (includeCurrentSchema) {
                    currentSchema = schema
                }
            }
        }
    }

    /**
     * 构造 Flyway 实例，允许尚无迁移脚本时不因目录缺失报错。
     *
     * @param dataSource 目标数据源
     * @param type 数据库类型
     * @param schema 目标 Schema 名称
     * @param createSchemas 是否允许 Flyway 在迁移时自动创建不存在的 Schema
     * @param ignorePendingOnValidate 校验阶段是否忽略尚未执行的待迁移脚本
     * @return 配置完成的 [Flyway] 实例
     */
    fun buildFlyway(
        dataSource: DataSource,
        type: DatabaseType,
        schema: String,
        createSchemas: Boolean,
        ignorePendingOnValidate: Boolean
    ): Flyway {
        val config: FluentConfiguration = Flyway.configure()
            .dataSource(dataSource)
            .schemas(schema)
            .defaultSchema(schema)
            .createSchemas(createSchemas)
            .locations(type.migrationLocation)
            .failOnMissingLocations(false)
            .validateMigrationNaming(true)
            .baselineOnMigrate(false)
            .cleanDisabled(true)

        if (ignorePendingOnValidate) {
            config.ignoreMigrationPatterns("*:pending")
        }

        return config.load()
    }

    /**
     * 统计类路径下待迁移脚本（`V*.sql`）数量，用于目标 Schema 尚不存在时的预检展示。
     *
     * @param type 数据库类型
     * @return 扫描到的版本化迁移脚本数量
     */
    fun countClasspathMigrations(type: DatabaseType): Int {
        val path = type.migrationLocation.removePrefix("classpath:").trimStart('/')
        val pattern = "classpath*:$path/V*.sql"
        val resources = PathMatchingResourcePatternResolver().getResources(pattern)
        return resources.count { it.exists() }
    }
}
