package com.mewrix.flowloom.core.database

import com.mewrix.flowloom.core.storage.file.HomeDirectoryInitializer
import org.flywaydb.core.api.FlywayException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.sqlite.SQLiteDataSource
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

/**
 * 数据库连通性、权限、空库与 Flyway 迁移预检服务。
 *
 * 所有检测操作均为无副作用或事务回滚探测：
 * - PostgreSQL：依次执行连通性、权限、空库与 Flyway 迁移预检；
 * - SQLite（固定路径 `{homeDir}/database/flowloom.db`）：仅检测并报告文件是否存在、目录/文件读写权限以及是否已有存在的数据。
 *
 * @param homeDirectoryInitializer Flowloom 数据根目录初始化器，用于解析固定 SQLite 文件路径
 */
@Service
class DatabaseProbeService(
    private val homeDirectoryInitializer: HomeDirectoryInitializer
) {
    companion object {
        private const val SQLSTATE_INVALID_PASSWORD = "28P01"
        private const val SQLSTATE_INVALID_AUTHORIZATION = "28000"
        private const val SQLSTATE_INVALID_CATALOG = "3D000"
        private const val SQLSTATE_INSUFFICIENT_PRIVILEGE = "42501"
        private const val SQLSTATE_READ_ONLY_TRANSACTION = "25006"
        private const val FLYWAY_HISTORY_TABLE = "flyway_schema_history"
    }

    private val log = LoggerFactory.getLogger(DatabaseProbeService::class.java)

    /**
     * 对目标数据库执行无副作用探测。
     *
     * @param spec 待探测的数据库连接规格
     * @return 包含探测明细与汇总结果的 [DatabaseProbeResult]
     */
    fun probe(spec: DatabaseConnectionSpec): DatabaseProbeResult =
        when (spec.type) {
            DatabaseType.POSTGRESQL -> probePostgresql(spec)
            DatabaseType.SQLITE -> probeSqlite(spec)
        }

    /**
     * 对 PostgreSQL 执行三阶段探测。
     */
    private fun probePostgresql(spec: DatabaseConnectionSpec): DatabaseProbeResult {
        val schema = requireNotNull(spec.schema?.trim()?.takeIf { it.isNotEmpty() }) {
            "Database schema must not be blank"
        }

        val dataSource = DatabaseSupport.buildDriverDataSource(
            spec = spec,
            homeDir = homeDirectoryInitializer.homeDir,
            connectTimeoutSeconds = 5,
            socketTimeoutSeconds = 10
        )

        val connection = try {
            dataSource.connection
        } catch (ex: SQLException) {
            val maintenanceDb = spec.type.maintenanceDatabase
            if (ex.sqlState == SQLSTATE_INVALID_CATALOG &&
                spec.createIfMissing &&
                spec.type.supportsCreateIfMissing &&
                maintenanceDb != null &&
                !spec.database.equals(maintenanceDb, ignoreCase = true)
            ) {
                return probeMissingDatabaseViaMaintenance(spec, maintenanceDb)
            }

            val code = classifyConnectionError(ex)
            val detail = sanitizeExceptionMessage(ex)
            log.debug("Database connectivity probe failed with SQLState={}: {}", ex.sqlState, detail)
            return failAtConnectivity(code, detail, databaseVersion = null)
        }

        val checks = mutableListOf<DatabaseCheckItem>()
        connection.use { conn ->
            val connectivityFailure = checkConnectivityAndVersion(conn, spec)
            if (connectivityFailure != null) {
                return failAtConnectivity(
                    connectivityFailure.first,
                    connectivityFailure.second,
                    connectivityFailure.third
                )
            }
            val databaseVersion = conn.metaData.databaseProductVersion
            checks += DatabaseCheckItem(
                stage = DatabaseCheckStage.CONNECTIVITY,
                status = DatabaseCheckStatus.PASSED,
                detail = databaseVersion
            )

            val schemaExists = try {
                schemaExists(conn, schema)
            } catch (ex: SQLException) {
                val detail = sanitizeExceptionMessage(ex)
                return failAtPermissions(checks, databaseVersion, DatabaseErrorCode.DATABASE_PERMISSION_DENIED, detail)
            }

            val permissionFailure = checkPermissions(conn, spec, schema, schemaExists)
            if (permissionFailure != null) {
                return failAtPermissions(checks, databaseVersion, permissionFailure.first, permissionFailure.second)
            }
            checks += DatabaseCheckItem(
                stage = DatabaseCheckStage.PERMISSIONS,
                status = DatabaseCheckStatus.PASSED
            )

            val migrationResult = checkCleanlinessAndMigration(conn, dataSource, spec, schema, schemaExists)
            if (migrationResult.errorCode != null) {
                checks += DatabaseCheckItem(
                    stage = DatabaseCheckStage.MIGRATION,
                    status = DatabaseCheckStatus.FAILED,
                    errorCode = migrationResult.errorCode,
                    detail = migrationResult.detail
                )
                return DatabaseProbeResult(
                    success = false,
                    databaseVersion = databaseVersion,
                    pendingMigrations = migrationResult.pendingCount,
                    checks = checks,
                    failureCode = migrationResult.errorCode,
                    failureDetail = migrationResult.detail
                )
            }

            checks += DatabaseCheckItem(
                stage = DatabaseCheckStage.MIGRATION,
                status = DatabaseCheckStatus.PASSED,
                detail = migrationResult.detail
            )

            return DatabaseProbeResult(
                success = true,
                databaseVersion = databaseVersion,
                pendingMigrations = migrationResult.pendingCount,
                checks = checks
            )
        }
    }

    /**
     * 对固定路径 `{homeDir}/database/flowloom.db` 执行无副作用专项探测，
     * 仅返回并校验权限、文件是否存在以及是否已有存在的数据（不主动创建缺失文件或目录，不开启 WAL）。
     */
    private fun probeSqlite(spec: DatabaseConnectionSpec): DatabaseProbeResult {
        val targetPath = DatabaseSupport.resolveSqliteDatabasePath(homeDirectoryInitializer.homeDir)
        val targetPathText = targetPath.toString()

        if (Files.isDirectory(targetPath)) {
            return sqliteFailure(
                path = targetPathText,
                exists = true,
                writable = false,
                hasExistingData = null,
                code = DatabaseErrorCode.DATABASE_INVALID_CONFIG,
                detail = "SQLite database path '$targetPath' points to a directory"
            )
        }

        // 先检查文件是否存在：SQLite 连接不存在的路径会自动生成 0 字节文件，必须提前拦截
        if (!Files.exists(targetPath)) {
            return probeMissingSqliteFile(spec, targetPath)
        }

        if (!Files.isRegularFile(targetPath)) {
            return sqliteFailure(
                path = targetPathText,
                exists = true,
                writable = false,
                hasExistingData = null,
                code = DatabaseErrorCode.DATABASE_INVALID_CONFIG,
                detail = "SQLite database path '$targetPath' is not a regular file"
            )
        }

        val parentDir = targetPath.parent
        val fsWritable = Files.isWritable(targetPath) && (parentDir == null || Files.isWritable(parentDir))
        if (!Files.isReadable(targetPath)) {
            return sqliteFailure(
                path = targetPathText,
                exists = true,
                writable = false,
                hasExistingData = null,
                code = DatabaseErrorCode.DATABASE_PERMISSION_DENIED,
                detail = "SQLite database file '$targetPath' is not readable"
            )
        }

        val dataSource = DatabaseSupport.buildDriverDataSource(
            spec = spec,
            homeDir = homeDirectoryInitializer.homeDir,
            connectTimeoutSeconds = 5,
            socketTimeoutSeconds = 10,
            enableWal = false
        )

        val connection = try {
            dataSource.connection
        } catch (ex: SQLException) {
            val detail = sanitizeExceptionMessage(ex)
            log.debug("SQLite probe failed while opening file: {}", detail)
            return sqliteFailure(
                path = targetPathText,
                exists = true,
                writable = fsWritable,
                hasExistingData = null,
                code = DatabaseErrorCode.DATABASE_CONNECTION_FAILED,
                detail = detail
            )
        }

        connection.use { conn ->
            val connectivityFailure = checkSqliteConnectivityAndVersion(conn, spec)
            if (connectivityFailure != null) {
                return sqliteFailure(
                    path = targetPathText,
                    exists = true,
                    writable = fsWritable,
                    hasExistingData = null,
                    code = connectivityFailure.first,
                    detail = connectivityFailure.second
                )
            }

            val existingObjects = runCatching { countSqliteUserObjects(conn) }.getOrNull()
            val hasExistingData = existingObjects?.let { it > 0 }

            val permissionFailure = checkSqlitePermissions(conn, targetPath)
            if (permissionFailure != null) {
                return sqliteFailure(
                    path = targetPathText,
                    exists = true,
                    writable = false,
                    hasExistingData = hasExistingData,
                    code = permissionFailure.first,
                    detail = permissionFailure.second
                )
            }

            if (existingObjects == null) {
                return sqliteFailure(
                    path = targetPathText,
                    exists = true,
                    writable = true,
                    hasExistingData = null,
                    code = DatabaseErrorCode.DATABASE_PERMISSION_DENIED,
                    detail = "Unable to inspect existing tables in SQLite database '$targetPath'"
                )
            }

            if (existingObjects > 0) {
                return sqliteFailure(
                    path = targetPathText,
                    exists = true,
                    writable = true,
                    hasExistingData = true,
                    code = DatabaseErrorCode.DATABASE_SCHEMA_NOT_EMPTY,
                    detail = "SQLite database file '$targetPath' already contains $existingObjects existing object(s)"
                )
            }

            val migrationResult = validateFlywayMigrations(dataSource, spec, schema = null)
            if (migrationResult.errorCode != null) {
                return sqliteFailure(
                    path = targetPathText,
                    exists = true,
                    writable = true,
                    hasExistingData = false,
                    code = migrationResult.errorCode,
                    detail = migrationResult.detail ?: "SQLite migration validation failed"
                )
            }

            return DatabaseProbeResult(
                success = true,
                sqlite = SqliteProbeDetails(
                    path = targetPathText,
                    exists = true,
                    writable = true,
                    hasExistingData = false
                )
            )
        }
    }

    /**
     * 当固定路径 `flowloom.db` 尚不存在时：
     * 1. 查找最近已存在的祖先目录并通过临时文件验证实际读写权限（探测完毕立即删除，零残留）；
     * 2. 通过 `:memory:` 连接校验内置 SQLite 引擎可用且版本满足要求；
     * 3. 明确报告文件不存在（`exists = false`）且无已有数据（`hasExistingData = false`）。
     */
    private fun probeMissingSqliteFile(
        spec: DatabaseConnectionSpec,
        targetPath: Path
    ): DatabaseProbeResult {
        val targetPathText = targetPath.toString()
        val ancestor = findExistingAncestor(targetPath.parent)
            ?: return sqliteFailure(
                path = targetPathText,
                exists = false,
                writable = false,
                hasExistingData = false,
                code = DatabaseErrorCode.DATABASE_CONNECTION_FAILED,
                detail = "No existing ancestor directory found for '$targetPath'"
            )

        if (!Files.isDirectory(ancestor)) {
            return sqliteFailure(
                path = targetPathText,
                exists = false,
                writable = false,
                hasExistingData = false,
                code = DatabaseErrorCode.DATABASE_INVALID_CONFIG,
                detail = "Parent path '$ancestor' is not a directory"
            )
        }

        val writeFailure = verifyDirectoryWritable(ancestor)
        if (writeFailure != null) {
            return sqliteFailure(
                path = targetPathText,
                exists = false,
                writable = false,
                hasExistingData = false,
                code = writeFailure.first,
                detail = writeFailure.second
            )
        }

        val memoryDataSource = SQLiteDataSource().apply {
            url = "jdbc:sqlite::memory:"
        }
        try {
            memoryDataSource.connection.use { conn ->
                val connectivityFailure = checkConnectivityAndVersion(conn, spec)
                if (connectivityFailure != null) {
                    return sqliteFailure(
                        path = targetPathText,
                        exists = false,
                        writable = true,
                        hasExistingData = false,
                        code = connectivityFailure.first,
                        detail = connectivityFailure.second
                    )
                }
            }
        } catch (ex: SQLException) {
            return sqliteFailure(
                path = targetPathText,
                exists = false,
                writable = true,
                hasExistingData = false,
                code = DatabaseErrorCode.DATABASE_CONNECTION_FAILED,
                detail = sanitizeExceptionMessage(ex)
            )
        }

        return DatabaseProbeResult(
            success = true,
            sqlite = SqliteProbeDetails(
                path = targetPathText,
                exists = false,
                writable = true,
                hasExistingData = false
            )
        )
    }

    /**
     * 构造 SQLite 探测失败结果，保留已识别的权限、存在性与已有数据状态。
     */
    private fun sqliteFailure(
        path: String,
        exists: Boolean,
        writable: Boolean,
        hasExistingData: Boolean?,
        code: DatabaseErrorCode,
        detail: String
    ): DatabaseProbeResult = DatabaseProbeResult(
        success = false,
        sqlite = SqliteProbeDetails(
            path = path,
            exists = exists,
            writable = writable,
            hasExistingData = hasExistingData
        ),
        failureCode = code,
        failureDetail = detail
    )

    /**
     * 校验已存在 SQLite 文件的连通性、文件头合法性与最低版本。
     * 除了 `SELECT 1` 外还执行 `PRAGMA schema_version`，确保非 SQLite 格式文件在此阶段即被拦截。
     */
    private fun checkSqliteConnectivityAndVersion(
        conn: Connection,
        spec: DatabaseConnectionSpec
    ): Triple<DatabaseErrorCode, String, String?>? {
        val baseFailure = checkConnectivityAndVersion(conn, spec)
        if (baseFailure != null) return baseFailure

        return try {
            conn.createStatement().use { stmt ->
                stmt.executeQuery("PRAGMA schema_version").close()
            }
            null
        } catch (ex: SQLException) {
            Triple(DatabaseErrorCode.DATABASE_CONNECTION_FAILED, sanitizeExceptionMessage(ex), null)
        }
    }

    /**
     * 校验已存在 SQLite 文件及其父目录可写、非 `query_only`，并在回滚事务中探测 DDL/DML 写权限。
     */
    private fun checkSqlitePermissions(
        conn: Connection,
        targetPath: Path
    ): Pair<DatabaseErrorCode, String>? {
        val parentDir = targetPath.parent
        if (!Files.isWritable(targetPath)) {
            return DatabaseErrorCode.DATABASE_READ_ONLY to "SQLite database file '$targetPath' is read-only"
        }
        if (parentDir != null && !Files.isWritable(parentDir)) {
            return DatabaseErrorCode.DATABASE_READ_ONLY to "Parent directory '$parentDir' of SQLite database is not writable"
        }

        return try {
            val isQueryOnly = conn.createStatement().use { stmt ->
                stmt.executeQuery("PRAGMA query_only").use { rs ->
                    rs.next() && rs.getInt(1) != 0
                }
            }
            if (isQueryOnly) {
                return DatabaseErrorCode.DATABASE_READ_ONLY to "SQLite connection is in query_only mode"
            }

            runSqliteTransactionalDdlProbe(conn)
            null
        } catch (ex: SQLException) {
            val message = sanitizeExceptionMessage(ex)
            val code = if (message.contains("readonly", ignoreCase = true) ||
                message.contains("read-only", ignoreCase = true)
            ) {
                DatabaseErrorCode.DATABASE_READ_ONLY
            } else {
                DatabaseErrorCode.DATABASE_PERMISSION_DENIED
            }
            code to message
        }
    }

    /**
     * 在显式事务中测试 SQLite 建表、改表与 CRUD，完成后回滚以确保零残留且不产生 WAL 附属文件。
     */
    private fun runSqliteTransactionalDdlProbe(conn: Connection) {
        val probeTable = "_flowloom_probe_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val quotedTable = DatabaseSupport.quoteIdentifier(probeTable)

        val previousAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            conn.createStatement().use { stmt ->
                stmt.execute("CREATE TABLE $quotedTable (id INTEGER PRIMARY KEY, probe_value TEXT NOT NULL)")
                stmt.execute("ALTER TABLE $quotedTable ADD COLUMN probe_flag INTEGER NOT NULL DEFAULT 1")
                stmt.execute("INSERT INTO $quotedTable (id, probe_value) VALUES (1, 'ok')")
                stmt.executeQuery("SELECT probe_value FROM $quotedTable WHERE id = 1").close()
                stmt.execute("UPDATE $quotedTable SET probe_value = 'ok2' WHERE id = 1")
                stmt.execute("DELETE FROM $quotedTable WHERE id = 1")
                stmt.execute("DROP TABLE $quotedTable")
            }
        } finally {
            runCatching { conn.rollback() }
            runCatching { conn.autoCommit = previousAutoCommit }
        }
    }

    /**
     * 统计 SQLite 中非内部保留（排除 `sqlite_*`）的对象数量。
     */
    private fun countSqliteUserObjects(conn: Connection): Int {
        val sql = """
            SELECT COUNT(*)
            FROM sqlite_master
            WHERE name NOT LIKE 'sqlite\_%' ESCAPE '\'
        """.trimIndent()
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }

    private fun findExistingAncestor(start: Path?): Path? {
        var current = start
        while (current != null) {
            if (Files.exists(current)) {
                return current
            }
            current = current.parent
        }
        return null
    }

    private fun verifyDirectoryWritable(dir: Path): Pair<DatabaseErrorCode, String>? =
        try {
            if (!Files.isReadable(dir)) {
                return DatabaseErrorCode.DATABASE_PERMISSION_DENIED to "No read permission on directory '$dir'"
            }
            val probeFile = Files.createTempFile(dir, ".flowloom-probe-", ".tmp")
            Files.deleteIfExists(probeFile)
            null
        } catch (ex: AccessDeniedException) {
            DatabaseErrorCode.DATABASE_PERMISSION_DENIED to
                    "No write permission on directory '$dir': ${sanitizeExceptionMessage(ex)}"
        } catch (ex: IOException) {
            val detail = sanitizeExceptionMessage(ex)
            val code = if (detail.contains("read-only", ignoreCase = true) ||
                detail.contains("readonly", ignoreCase = true)
            ) {
                DatabaseErrorCode.DATABASE_READ_ONLY
            } else {
                DatabaseErrorCode.DATABASE_PERMISSION_DENIED
            }
            code to "Cannot write to directory '$dir': $detail"
        }

    /**
     * 目标数据库尚不存在且开启 `createIfMissing` 时，通过维护库（如 `postgres`）探测：
     * 1. 校验网络连通、账号认证与数据库主版本；
     * 2. 校验非只读库且当前账号具备 `CREATEDB`（或超级用户）建库权限；
     * 3. 跳过空库与 Flyway 迁移预检（标记为 [DatabaseCheckStatus.SKIPPED]）。
     *
     * @param spec 目标数据库连接规格
     * @param maintenanceDb 维护库名称
     * @return 探测结果 [DatabaseProbeResult]
     */
    private fun probeMissingDatabaseViaMaintenance(
        spec: DatabaseConnectionSpec,
        maintenanceDb: String
    ): DatabaseProbeResult {
        val maintenanceSpec = spec.withDatabase(maintenanceDb)
        val maintenanceDataSource = DatabaseSupport.buildDriverDataSource(
            spec = maintenanceSpec,
            homeDir = homeDirectoryInitializer.homeDir,
            connectTimeoutSeconds = 5,
            socketTimeoutSeconds = 10
        )

        val connection = try {
            maintenanceDataSource.connection
        } catch (ex: SQLException) {
            val code = classifyConnectionError(ex)
            val detail = sanitizeExceptionMessage(ex)
            log.debug("Maintenance database probe failed with SQLState={}: {}", ex.sqlState, detail)
            return failAtConnectivity(code, detail, databaseVersion = null)
        }

        val checks = mutableListOf<DatabaseCheckItem>()
        connection.use { conn ->
            val connectivityFailure = checkConnectivityAndVersion(conn, maintenanceSpec)
            if (connectivityFailure != null) {
                return failAtConnectivity(
                    connectivityFailure.first,
                    connectivityFailure.second,
                    connectivityFailure.third
                )
            }
            val databaseVersion = conn.metaData.databaseProductVersion
            checks += DatabaseCheckItem(
                stage = DatabaseCheckStage.CONNECTIVITY,
                status = DatabaseCheckStatus.PASSED,
                detail = "$databaseVersion (checked via '$maintenanceDb'; database '${spec.database}' will be created on confirm)"
            )

            val permissionFailure = checkCreateDatabasePermissions(conn, spec.database)
            if (permissionFailure != null) {
                return failAtPermissions(checks, databaseVersion, permissionFailure.first, permissionFailure.second)
            }
            checks += DatabaseCheckItem(
                stage = DatabaseCheckStage.PERMISSIONS,
                status = DatabaseCheckStatus.PASSED,
                detail = "Verified CREATEDB privilege for creating database '${spec.database}'"
            )

            checks += DatabaseCheckItem(
                stage = DatabaseCheckStage.MIGRATION,
                status = DatabaseCheckStatus.SKIPPED,
                detail = "Database '${spec.database}' does not exist yet; emptiness and migration checks skipped until creation"
            )

            return DatabaseProbeResult(
                success = true,
                databaseVersion = databaseVersion,
                pendingMigrations = DatabaseSupport.countClasspathMigrations(spec.type),
                checks = checks
            )
        }
    }

    /**
     * 校验当前维护库会话可写，且当前用户拥有创建目标数据库的权限（`CREATEDB` 或超级用户）。
     *
     * @param conn 已连接维护库的 JDBC 连接
     * @param targetDatabase 待创建的数据库名称
     * @return 检查失败时返回 `(错误码, 详情)`；通过时返回 null
     */
    private fun checkCreateDatabasePermissions(
        conn: Connection,
        targetDatabase: String
    ): Pair<DatabaseErrorCode, String>? {
        return try {
            if (isTransactionReadOnly(conn)) {
                return DatabaseErrorCode.DATABASE_READ_ONLY to "Connected database session is read-only"
            }

            if (databaseExists(conn, targetDatabase)) {
                return DatabaseErrorCode.DATABASE_PERMISSION_DENIED to
                        "Database '$targetDatabase' already exists but current user cannot connect to it"
            }

            if (!hasCreateDatabasePrivilege(conn)) {
                return DatabaseErrorCode.DATABASE_PERMISSION_DENIED to
                        "Current database user lacks CREATEDB privilege to create database '$targetDatabase'"
            }

            null
        } catch (ex: SQLException) {
            DatabaseErrorCode.DATABASE_PERMISSION_DENIED to sanitizeExceptionMessage(ex)
        }
    }

    /**
     * 检查连接活性与数据库主/次版本号是否满足最低要求。
     *
     * @param conn 已建立的 JDBC 连接
     * @param spec 目标数据库连接规格
     * @return 检查失败时返回 `(错误码, 详情, 已识别版本号)`；通过时返回 null
     */
    private fun checkConnectivityAndVersion(
        conn: Connection,
        spec: DatabaseConnectionSpec
    ): Triple<DatabaseErrorCode, String, String?>? {
        return try {
            if (!conn.isValid(5)) {
                return Triple(
                    DatabaseErrorCode.DATABASE_CONNECTION_FAILED,
                    "Database connection validation failed",
                    null
                )
            }
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT 1").close()
            }
            val meta = conn.metaData
            val versionText = meta.databaseProductVersion
            val major = meta.databaseMajorVersion
            val minor = meta.databaseMinorVersion
            if (major < spec.type.minimumMajorVersion ||
                (major == spec.type.minimumMajorVersion && minor < spec.type.minimumMinorVersion)
            ) {
                Triple(
                    DatabaseErrorCode.DATABASE_VERSION_UNSUPPORTED,
                    "${spec.type.displayName} version $major.$minor is below minimum required ${spec.type.minimumMajorVersion}.${spec.type.minimumMinorVersion}",
                    versionText
                )
            } else {
                null
            }
        } catch (ex: SQLException) {
            Triple(classifyConnectionError(ex), sanitizeExceptionMessage(ex), null)
        }
    }

    /**
     * 校验非只读库、Schema/建库权限，并在回滚事务中探测建表/改表/读写/删表权限。
     *
     * @param conn 已建立的 JDBC 连接
     * @param spec 目标数据库连接规格
     * @param schema 目标 Schema 名称
     * @param schemaExists 目标 Schema 当前是否已存在
     * @return 检查失败时返回 `(错误码, 详情)`；通过时返回 null
     */
    private fun checkPermissions(
        conn: Connection,
        spec: DatabaseConnectionSpec,
        schema: String,
        schemaExists: Boolean
    ): Pair<DatabaseErrorCode, String>? {
        return try {
            if (isTransactionReadOnly(conn)) {
                return DatabaseErrorCode.DATABASE_READ_ONLY to "Connected database session is read-only"
            }

            if (schemaExists) {
                val (hasUsage, hasCreate) = querySchemaPrivileges(conn, schema)
                if (!hasUsage || !hasCreate) {
                    return DatabaseErrorCode.DATABASE_PERMISSION_DENIED to
                            "Missing USAGE or CREATE privilege on schema '$schema'"
                }
            } else if (!hasDatabaseCreatePrivilege(conn)) {
                return DatabaseErrorCode.DATABASE_PERMISSION_DENIED to
                        "Schema '$schema' does not exist and current user lacks CREATE privilege on database '${spec.database}'"
            }

            runTransactionalDdlProbe(conn, schema, schemaExists)
            null
        } catch (ex: SQLException) {
            val code = if (ex.sqlState == SQLSTATE_READ_ONLY_TRANSACTION) {
                DatabaseErrorCode.DATABASE_READ_ONLY
            } else {
                DatabaseErrorCode.DATABASE_PERMISSION_DENIED
            }
            code to sanitizeExceptionMessage(ex)
        }
    }

    /**
     * 在显式事务内测试创建临时表、改表、DML 读写与删表，随后强制回滚以确保对目标库零残留。
     *
     * @param conn 已建立的 JDBC 连接
     * @param schema 目标 Schema 名称
     * @param schemaExists 目标 Schema 是否已存在
     * @throws SQLException 权限不足或数据库拒绝写入时抛出
     */
    private fun runTransactionalDdlProbe(conn: Connection, schema: String, schemaExists: Boolean) {
        val quotedSchema = DatabaseSupport.quoteIdentifier(schema)
        val probeTable = "_flowloom_probe_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val quotedTable = DatabaseSupport.quoteIdentifier(probeTable)

        val previousAutoCommit = conn.autoCommit
        conn.autoCommit = false
        try {
            conn.createStatement().use { stmt ->
                if (!schemaExists) {
                    stmt.execute("CREATE SCHEMA $quotedSchema")
                }
                stmt.execute("SET LOCAL search_path TO $quotedSchema")
                stmt.execute("CREATE TABLE $quotedTable (id INT PRIMARY KEY, probe_value TEXT NOT NULL)")
                stmt.execute("ALTER TABLE $quotedTable ADD COLUMN probe_flag BOOLEAN NOT NULL DEFAULT TRUE")
                stmt.execute("INSERT INTO $quotedTable (id, probe_value) VALUES (1, 'ok')")
                stmt.executeQuery("SELECT probe_value FROM $quotedTable WHERE id = 1").close()
                stmt.execute("UPDATE $quotedTable SET probe_value = 'ok2' WHERE id = 1")
                stmt.execute("DELETE FROM $quotedTable WHERE id = 1")
                stmt.execute("DROP TABLE $quotedTable")
            }
        } finally {
            runCatching { conn.rollback() }
            runCatching { conn.autoCommit = previousAutoCommit }
        }
    }

    /**
     * 检查目标数据库/Schema 是否为空或无残留数据，并运行 Flyway 迁移脚本预检：
     * - 目标 Schema 下若存在任何表、视图、物化视图、外部表或序列（包括已有 `flyway_schema_history`），均视为非空，避免污染已有库或跨版本残留数据；
     * - 同时若采用默认 Schema（如 `public`），检查整库所有用户 Schema 均无已有对象；
     * - 对空 Schema 仍运行 Flyway `validateWithResult()`（`createSchemas = false`）校验本地迁移脚本命名与合法性。
     *
     * @param conn 已建立的 JDBC 连接
     * @param dataSource 结构化驱动数据源
     * @param spec 目标数据库连接规格
     * @param schema 目标 Schema 名称
     * @param schemaExists 目标 Schema 当前是否已存在
     * @return 迁移预检结果
     */
    private fun checkCleanlinessAndMigration(
        conn: Connection,
        dataSource: DataSource,
        spec: DatabaseConnectionSpec,
        schema: String,
        schemaExists: Boolean
    ): MigrationCheckOutcome {
        val nonEmptyDetails = try {
            inspectNonEmptyDatabaseOrSchema(conn, spec, schema, schemaExists)
        } catch (ex: SQLException) {
            return MigrationCheckOutcome(
                errorCode = DatabaseErrorCode.DATABASE_PERMISSION_DENIED,
                pendingCount = 0,
                detail = sanitizeExceptionMessage(ex)
            )
        }

        if (nonEmptyDetails != null) {
            return MigrationCheckOutcome(
                errorCode = DatabaseErrorCode.DATABASE_SCHEMA_NOT_EMPTY,
                pendingCount = 0,
                detail = nonEmptyDetails
            )
        }

        if (!schemaExists) {
            val pending = DatabaseSupport.countClasspathMigrations(spec.type)
            return MigrationCheckOutcome(
                errorCode = null,
                pendingCount = pending,
                detail = "Target schema '$schema' does not exist yet and will be created during migration"
            )
        }

        return validateFlywayMigrations(dataSource, spec, schema)
    }

    /**
     * 运行只读 Flyway 脚本校验（`createSchemas = false`）并检查历史迁移状态。
     */
    private fun validateFlywayMigrations(
        dataSource: DataSource,
        spec: DatabaseConnectionSpec,
        schema: String?
    ): MigrationCheckOutcome =
        try {
            val flyway = DatabaseSupport.buildFlyway(
                dataSource = dataSource,
                type = spec.type,
                schema = schema,
                createSchemas = false,
                ignorePendingOnValidate = true
            )
            val validateResult = flyway.validateWithResult()
            if (!validateResult.validationSuccessful) {
                val message = validateResult.allErrorMessages.ifBlank { "Flyway validation failed" }
                return MigrationCheckOutcome(
                    errorCode = DatabaseErrorCode.DATABASE_MIGRATION_VALIDATION_FAILED,
                    pendingCount = 0,
                    detail = message
                )
            }

            val info = flyway.info()
            if (info.all().any { it.state.isFailed }) {
                return MigrationCheckOutcome(
                    errorCode = DatabaseErrorCode.DATABASE_MIGRATION_HISTORY_FAILED,
                    pendingCount = info.pending().size,
                    detail = "Found failed migration records in '$FLYWAY_HISTORY_TABLE'"
                )
            }

            MigrationCheckOutcome(
                errorCode = null,
                pendingCount = info.pending().size,
                detail = null
            )
        } catch (ex: FlywayException) {
            MigrationCheckOutcome(
                errorCode = DatabaseErrorCode.DATABASE_MIGRATION_VALIDATION_FAILED,
                pendingCount = 0,
                detail = sanitizeExceptionMessage(ex)
            )
        }

    /**
     * 检查目标 Schema（及使用默认 Schema 时的整个数据库用户命名空间）是否包含任何表/视图/序列对象。
     *
     * @param conn JDBC 连接
     * @param spec 数据库连接规格
     * @param schema 目标 Schema 名称
     * @param schemaExists 目标 Schema 是否已存在
     * @return 非空时返回冲突描述；完全为空返回 null
     * @throws SQLException 查询系统目录失败时抛出
     */
    private fun inspectNonEmptyDatabaseOrSchema(
        conn: Connection,
        spec: DatabaseConnectionSpec,
        schema: String,
        schemaExists: Boolean
    ): String? {
        if (schemaExists) {
            val schemaObjects = countUserRelationsInSchema(conn, schema)
            if (schemaObjects > 0) {
                return "Target schema '$schema' is not empty ($schemaObjects existing object(s) found)"
            }
        }

        val defaultSchema = spec.type.defaultSchema
        if (defaultSchema != null && schema == defaultSchema) {
            val userObjectsInDatabase = countAllUserRelationsInDatabase(conn)
            if (userObjectsInDatabase > 0) {
                return "Target database '${spec.database}' is not empty ($userObjectsInDatabase existing object(s) found)"
            }
        }

        return null
    }

    /**
     * 查询当前连接是否处于只读事务模式。
     *
     * @param conn JDBC 连接
     * @return 为只读状态返回 true，否则返回 false
     * @throws SQLException 查询失败时抛出
     */
    private fun isTransactionReadOnly(conn: Connection): Boolean {
        conn.createStatement().use { stmt ->
            stmt.executeQuery("SHOW transaction_read_only").use { rs ->
                if (!rs.next()) return false
                val value = rs.getString(1) ?: return false
                return value.equals("on", ignoreCase = true) || value.equals("true", ignoreCase = true)
            }
        }
    }

    /**
     * 判断目标数据库是否已在实例中存在。
     *
     * @param conn 已连接维护库的 JDBC 连接
     * @param database 目标数据库名称
     * @return 已存在返回 true，否则返回 false
     * @throws SQLException 查询失败时抛出
     */
    private fun databaseExists(conn: Connection, database: String): Boolean {
        conn.prepareStatement("SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_database WHERE datname = ?)").use { ps ->
            ps.setString(1, database)
            ps.executeQuery().use { rs ->
                return rs.next() && rs.getBoolean(1)
            }
        }
    }

    /**
     * 查询当前数据库角色是否拥有 `CREATEDB` 或超级用户建库权限。
     *
     * @param conn 已连接维护库的 JDBC 连接
     * @return 具备建库权限返回 true，否则返回 false
     * @throws SQLException 查询失败时抛出
     */
    private fun hasCreateDatabasePrivilege(conn: Connection): Boolean {
        conn.createStatement().use { stmt ->
            stmt.executeQuery(
                "SELECT r.rolsuper OR r.rolcreatedb FROM pg_catalog.pg_roles r WHERE r.rolname = current_user"
            ).use { rs ->
                return rs.next() && rs.getBoolean(1)
            }
        }
    }

    /**
     * 判断指定 Schema 是否已存在。
     *
     * @param conn JDBC 连接
     * @param schema Schema 名称
     * @return 已存在返回 true，否则返回 false
     * @throws SQLException 查询失败时抛出
     */
    private fun schemaExists(conn: Connection, schema: String): Boolean {
        conn.prepareStatement("SELECT EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = ?)")
            .use { ps ->
                ps.setString(1, schema)
                ps.executeQuery().use { rs ->
                    return rs.next() && rs.getBoolean(1)
                }
            }
    }

    /**
     * 查询当前用户在目标 Schema 上的 USAGE 与 CREATE 权限。
     *
     * @param conn JDBC 连接
     * @param schema Schema 名称
     * @return `(是否拥有 USAGE 权限, 是否拥有 CREATE 权限)`
     * @throws SQLException 查询失败时抛出
     */
    private fun querySchemaPrivileges(conn: Connection, schema: String): Pair<Boolean, Boolean> {
        conn.prepareStatement("SELECT has_schema_privilege(?, 'USAGE'), has_schema_privilege(?, 'CREATE')").use { ps ->
            ps.setString(1, schema)
            ps.setString(2, schema)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return false to false
                return rs.getBoolean(1) to rs.getBoolean(2)
            }
        }
    }

    /**
     * 查询当前用户在当前数据库上是否拥有 CREATE 权限（用于按需创建新 Schema）。
     *
     * @param conn JDBC 连接
     * @return 拥有 CREATE 权限返回 true，否则返回 false
     * @throws SQLException 查询失败时抛出
     */
    private fun hasDatabaseCreatePrivilege(conn: Connection): Boolean {
        conn.createStatement().use { stmt ->
            stmt.executeQuery("SELECT has_database_privilege(current_database(), 'CREATE')").use { rs ->
                return rs.next() && rs.getBoolean(1)
            }
        }
    }

    /**
     * 统计指定 Schema 下已存在的表、分区表、视图、物化视图、外部表与序列数量。
     *
     * @param conn JDBC 连接
     * @param schema Schema 名称
     * @return 对象数量
     * @throws SQLException 查询失败时抛出
     */
    private fun countUserRelationsInSchema(conn: Connection, schema: String): Int {
        val sql = """
            SELECT COUNT(*)
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, schema)
            ps.executeQuery().use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }

    /**
     * 统计当前数据库所有非系统 Schema 中已存在的表、分区表、视图、物化视图、外部表与序列数量。
     *
     * @param conn JDBC 连接
     * @return 用户对象总数量
     * @throws SQLException 查询失败时抛出
     */
    private fun countAllUserRelationsInDatabase(conn: Connection): Int {
        val sql = """
            SELECT COUNT(*)
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname NOT IN ('pg_catalog', 'information_schema')
              AND n.nspname NOT LIKE 'pg\_%' ESCAPE '\'
              AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S')
        """.trimIndent()
        conn.createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }

    /**
     * 将 JDBC 异常映射为精确的业务错误码。
     *
     * @param ex JDBC 异常
     * @return 对应的 [DatabaseErrorCode]
     */
    private fun classifyConnectionError(ex: SQLException): DatabaseErrorCode =
        when (ex.sqlState) {
            SQLSTATE_INVALID_PASSWORD, SQLSTATE_INVALID_AUTHORIZATION -> DatabaseErrorCode.DATABASE_AUTH_FAILED
            SQLSTATE_INVALID_CATALOG -> DatabaseErrorCode.DATABASE_NOT_FOUND
            SQLSTATE_INSUFFICIENT_PRIVILEGE -> DatabaseErrorCode.DATABASE_PERMISSION_DENIED
            else -> DatabaseErrorCode.DATABASE_CONNECTION_FAILED
        }

    /**
     * 构造在连通性阶段即终止的失败探测结果，后续阶段标为 SKIPPED。
     *
     * @param code 业务错误码
     * @param detail 错误详情
     * @param databaseVersion 已识别到的数据库版本（如有）
     * @return [DatabaseProbeResult]
     */
    private fun failAtConnectivity(
        code: DatabaseErrorCode,
        detail: String,
        databaseVersion: String?
    ): DatabaseProbeResult = DatabaseProbeResult(
        success = false,
        databaseVersion = databaseVersion,
        pendingMigrations = 0,
        checks = listOf(
            DatabaseCheckItem(DatabaseCheckStage.CONNECTIVITY, DatabaseCheckStatus.FAILED, code, detail),
            DatabaseCheckItem(DatabaseCheckStage.PERMISSIONS, DatabaseCheckStatus.SKIPPED),
            DatabaseCheckItem(DatabaseCheckStage.MIGRATION, DatabaseCheckStatus.SKIPPED)
        ),
        failureCode = code,
        failureDetail = detail
    )

    /**
     * 构造在权限探测阶段终止的失败探测结果，迁移阶段标为 SKIPPED。
     *
     * @param priorChecks 已完成的检查项列表
     * @param databaseVersion 已识别到的数据库版本
     * @param code 业务错误码
     * @param detail 错误详情
     * @return [DatabaseProbeResult]
     */
    private fun failAtPermissions(
        priorChecks: MutableList<DatabaseCheckItem>,
        databaseVersion: String?,
        code: DatabaseErrorCode,
        detail: String
    ): DatabaseProbeResult {
        priorChecks += DatabaseCheckItem(DatabaseCheckStage.PERMISSIONS, DatabaseCheckStatus.FAILED, code, detail)
        priorChecks += DatabaseCheckItem(DatabaseCheckStage.MIGRATION, DatabaseCheckStatus.SKIPPED)
        return DatabaseProbeResult(
            success = false,
            databaseVersion = databaseVersion,
            pendingMigrations = 0,
            checks = priorChecks,
            failureCode = code,
            failureDetail = detail
        )
    }

    /**
     * 提取单行简明异常信息，避免长堆栈透传给接口调用方。
     *
     * @param ex 异常实例
     * @return 清洗后的错误文本
     */
    private fun sanitizeExceptionMessage(ex: Throwable): String =
        ex.message?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: ex.javaClass.simpleName

    /**
     * 迁移预检阶段内部结果封装。
     *
     * @property errorCode 预检失败错误码，通过时为 null
     * @property pendingCount 待执行迁移脚本数量
     * @property detail 附加说明文本
     */
    private data class MigrationCheckOutcome(
        val errorCode: DatabaseErrorCode?,
        val pendingCount: Int,
        val detail: String?
    )
}
