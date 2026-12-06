package com.mewrix.flowloom.core.database

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.configuration.FluentConfiguration
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import java.nio.file.Path
import javax.sql.DataSource

/**
 * 内部使用的数据库参数校验、SQLite 固定路径解析、驱动 [DataSource] 构造与 Flyway 配置辅助工具。
 */
internal object DatabaseSupport {
    const val SQLITE_DATABASE_DIR = "database"
    const val SQLITE_DATABASE_FILE_NAME = "flowloom.db"
    const val SQLITE_RELATIVE_PATH = "$SQLITE_DATABASE_DIR/$SQLITE_DATABASE_FILE_NAME"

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
     * 解析固定的 SQLite 数据库文件落盘路径：`<homeDir>/database/flowloom.db`。
     *
     * @param homeDir Flowloom 数据根目录
     * @return 规范化后的绝对路径
     */
    fun resolveSqliteDatabasePath(homeDir: Path): Path =
        homeDir.toAbsolutePath().normalize()
            .resolve(SQLITE_DATABASE_DIR)
            .resolve(SQLITE_DATABASE_FILE_NAME)
            .normalize()

    /**
     * 对 SQL 标识符进行双引号转义，用于探测 SQL 中的库名、Schema 与临时表名拼接。
     *
     * @param identifier 已校验的 SQL 标识符
     * @return 双引号包裹后的安全 SQL 标识符
     */
    fun quoteIdentifier(identifier: String): String =
        "\"${identifier.replace("\"", "\"\"")}\""

    /**
     * 使用驱动原生结构化配置（PostgreSQL 使用 [PGSimpleDataSource]，SQLite 使用 [SQLiteConfig] + [SQLiteDataSource]）
     * 构建非池化数据源，避免拼接 JDBC URL 参数导致的注入或转义风险。
     *
     * @param spec 数据库连接规格
     * @param homeDir Flowloom 数据根目录，用于解析固定位置的 SQLite 文件
     * @param connectTimeoutSeconds TCP 建连与登录超时（秒）或 SQLite busy_timeout（秒）
     * @param socketTimeoutSeconds 单次网络读写超时（秒，仅网络库使用）
     * @param includeCurrentSchema 是否在连接初始化时设置默认 Schema（仅支持 Schema 的库生效）
     * @param enableWal SQLite 是否开启 WAL 日志模式与 NORMAL 同步策略（仅运行期与迁移时开启，探测阶段保持关闭）
     * @return 按字段配置完成的驱动 [DataSource]
     * @throws IllegalArgumentException 连接参数非法时抛出
     */
    fun buildDriverDataSource(
        spec: DatabaseConnectionSpec,
        homeDir: Path,
        connectTimeoutSeconds: Int = 5,
        socketTimeoutSeconds: Int = 10,
        includeCurrentSchema: Boolean = false,
        enableWal: Boolean = false
    ): DataSource =
        when (spec.type) {
            DatabaseType.POSTGRESQL -> {
                val host = spec.host.trim()
                val port = requireNotNull(spec.port) { "Database port must not be null" }
                val database = spec.database.trim()
                val username = spec.username.trim()
                val schema = spec.schema?.trim()
                val sslMode = spec.sslMode ?: DatabaseSslMode.PREFER

                require(isValidHost(host)) { "Invalid database host" }
                require(port in 1..65535) { "Database port must be between 1 and 65535" }
                require(isValidDatabaseName(database)) { "Invalid database name" }
                require(username.isNotEmpty()) { "Database username must not be blank" }
                if (includeCurrentSchema && spec.type.supportsSchema) {
                    require(!schema.isNullOrBlank() && isValidSchemaName(schema)) { "Invalid database schema name" }
                }

                PGSimpleDataSource().apply {
                    serverNames = arrayOf(host)
                    portNumbers = intArrayOf(port)
                    databaseName = database
                    user = username
                    password = spec.password
                    this.sslMode = sslMode.jdbcValue
                    loginTimeout = connectTimeoutSeconds
                    connectTimeout = connectTimeoutSeconds
                    socketTimeout = socketTimeoutSeconds
                    applicationName = "flowloom-core"
                    if (includeCurrentSchema && !schema.isNullOrBlank()) {
                        currentSchema = schema
                    }
                }
            }

            DatabaseType.SQLITE -> {
                val resolvedPath = resolveSqliteDatabasePath(homeDir)
                val config = SQLiteConfig().apply {
                    enforceForeignKeys(true)
                    setBusyTimeout(connectTimeoutSeconds.coerceAtLeast(1) * 1000)
                    if (enableWal) {
                        setJournalMode(SQLiteConfig.JournalMode.WAL)
                        setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
                    }
                }
                SQLiteDataSource(config).apply {
                    url = "jdbc:sqlite:$resolvedPath"
                }
            }
        }

    /**
     * 构造 Flyway 实例，允许尚无迁移脚本时不因目录缺失报错。
     * 仅对支持 Schema 的数据库（如 PostgreSQL）显式配置 `schemas`/`defaultSchema`/`createSchemas`。\n
     *
     * @param dataSource 目标数据源
     * @param type 数据库类型
     * @param schema 目标 Schema 名称；不支持 Schema 的数据库传 null
     * @param createSchemas 是否允许 Flyway 在迁移时自动创建不存在的 Schema
     * @param ignorePendingOnValidate 校验阶段是否忽略尚未执行的待迁移脚本
     * @return 配置完成的 [Flyway] 实例
     */
    fun buildFlyway(
        dataSource: DataSource,
        type: DatabaseType,
        schema: String?,
        createSchemas: Boolean,
        ignorePendingOnValidate: Boolean
    ): Flyway {
        val config: FluentConfiguration = Flyway.configure()
            .dataSource(dataSource)
            .locations(type.migrationLocation)
            .failOnMissingLocations(false)
            .validateMigrationNaming(true)
            .baselineOnMigrate(false)
            .cleanDisabled(true)

        if (type.supportsSchema && !schema.isNullOrBlank()) {
            config
                .schemas(schema)
                .defaultSchema(schema)
                .createSchemas(createSchemas)
        }

        if (ignorePendingOnValidate) {
            config.ignoreMigrationPatterns("*:pending")
        }

        return config.load()
    }

    /**
     * 统计类路径下待迁移脚本（`V*.sql`）数量，用于目标库或 Schema 尚不存在时的预检展示。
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
