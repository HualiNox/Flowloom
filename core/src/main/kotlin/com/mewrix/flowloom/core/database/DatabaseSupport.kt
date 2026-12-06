package com.mewrix.flowloom.core.database

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.configuration.FluentConfiguration
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.sql.DataSource

/**
 * 内部使用的数据库参数校验、SQLite 路径解析、驱动 [DataSource] 构造与 Flyway 配置辅助工具。
 */
internal object DatabaseSupport {
    private val HOST_FORBIDDEN_CHAR_PATTERN = Regex("[\\s/?&#\\\\@\\p{Cntrl}]")
    private val DATABASE_NAME_PATTERN = Regex("^[a-zA-Z0-9_.-]{1,63}$")
    private val SCHEMA_NAME_PATTERN = Regex("^[a-zA-Z_][a-zA-Z0-9_$-]{0,62}$")
    private val SQLITE_CONTROL_CHAR_PATTERN = Regex("[\\p{Cntrl}\\u0000]")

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
     * 校验 SQLite 数据库文件路径字符串的语法是否合法：
     * 拒绝空白路径、控制字符、`:memory:` 等 `:` 前缀伪路径、`file:` URI 前缀、
     * JDBC 参数/锚点分隔符（`?` / `#`）以及目录尾斜杠。
     *
     * @param rawPath 待校验的 SQLite 数据库文件路径
     * @return 语法合法返回 true，否则返回 false
     */
    fun isValidSqliteDatabasePath(rawPath: String): Boolean {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return false
        if (SQLITE_CONTROL_CHAR_PATTERN.containsMatchIn(trimmed)) return false
        if (trimmed.startsWith(":")) return false
        if (trimmed.startsWith("file:", ignoreCase = true)) return false
        if (trimmed.contains('?') || trimmed.contains('#')) return false
        if (trimmed.endsWith('/') || trimmed.endsWith('\\')) return false

        return try {
            val parsed = Path.of(trimmed)
            parsed.fileName != null
        } catch (_: InvalidPathException) {
            false
        }
    }

    /**
     * 解析并校验 SQLite 数据库文件的最终落盘路径。
     * - 相对路径统一解析到 `<homeDir>/database/` 下，且禁止通过 `..` 逃逸该目录；
     * - 绝对路径直接规范化，禁止指向 Flowloom 自身数据库配置文件 `database/database.json`。
     *
     * @param rawPath 用户提交的 SQLite 数据库文件路径
     * @param homeDir Flowloom 数据根目录
     * @return 规范化后的绝对路径
     * @throws IllegalArgumentException 路径格式非法、越界或与保留配置文件冲突时抛出
     */
    fun resolveSqliteDatabasePath(rawPath: String, homeDir: Path): Path {
        val trimmed = rawPath.trim()
        require(isValidSqliteDatabasePath(trimmed)) { "Invalid SQLite database file path" }

        val databaseRoot = homeDir.toAbsolutePath().normalize().resolve("database").normalize()
        val parsed = Path.of(trimmed)
        val resolved = if (parsed.isAbsolute) {
            parsed.toAbsolutePath().normalize()
        } else {
            require(parsed.root == null) { "Relative SQLite database path must not specify a root" }
            val candidate = databaseRoot.resolve(parsed).normalize()
            require(candidate.startsWith(databaseRoot) && candidate != databaseRoot) {
                "Relative SQLite database path must stay within $databaseRoot"
            }
            candidate
        }

        val configFile = databaseRoot.resolve("database.json").normalize()
        require(resolved != configFile) { "SQLite database file path cannot overwrite database.json" }
        require(resolved.fileName != null) { "Invalid SQLite database file path" }
        return resolved
    }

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
     * @param homeDir Flowloom 数据根目录，用于解析相对路径 SQLite 文件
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
                val resolvedPath = resolveSqliteDatabasePath(spec.database, homeDir)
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
     * 仅对支持 Schema 的数据库（如 PostgreSQL）显式配置 `schemas`/`defaultSchema`/`createSchemas`。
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
