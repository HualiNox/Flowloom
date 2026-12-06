package com.mewrix.flowloom.core.database

import com.mewrix.flowloom.core.storage.file.HomeDirectoryInitializer
import org.flywaydb.core.api.FlywayException
import org.springframework.stereotype.Service
import java.io.IOException
import java.nio.file.Files
import java.sql.SQLException
import javax.sql.DataSource

/**
 * 负责执行 Flyway 数据库结构迁移的服务，用于引导确认阶段及运行期延迟初始化时的增量迁移。
 *
 * @param homeDirectoryInitializer Flowloom 数据根目录初始化器，用于解析固定路径 SQLite 文件
 */
@Service
class DatabaseMigrator(
    private val homeDirectoryInitializer: HomeDirectoryInitializer
) {
    companion object {
        private const val SQLSTATE_INVALID_CATALOG = "3D000"
        private const val SQLSTATE_DUPLICATE_DATABASE = "42P04"
    }

    /**
     * 使用瞬时结构化数据源对指定数据库配置执行 Flyway 迁移。
     * - SQLite 固定保存在 `{homeDir}/database/flowloom.db`，若目录或文件不存在会自动创建后执行迁移；
     * - PostgreSQL 若开启 [DatabaseConnectionSpec.createIfMissing] 且目标数据库尚不存在，会先自动建库再迁移。
     *
     * @param spec 目标数据库连接规格
     * @return 本次实际执行的迁移脚本数量
     * @throws IllegalArgumentException 连接规格参数非法时抛出
     * @throws FlywayException 自动建库、迁移校验或执行失败时抛出
     */
    fun migrate(spec: DatabaseConnectionSpec): Int {
        if (spec.type == DatabaseType.SQLITE) {
            ensureSqliteDirectoryAndTarget()
        }

        val dataSource = DatabaseSupport.buildDriverDataSource(
            spec = spec,
            homeDir = homeDirectoryInitializer.homeDir,
            connectTimeoutSeconds = 5,
            socketTimeoutSeconds = 30,
            enableWal = spec.type == DatabaseType.SQLITE
        )
        if (spec.type == DatabaseType.POSTGRESQL && spec.createIfMissing && spec.type.supportsCreateIfMissing) {
            ensureDatabaseExists(spec, dataSource)
        }
        return migrate(dataSource, spec.type, spec.schema)
    }

    /**
     * 基于已有数据源执行 Flyway 迁移（仅对支持 Schema 的数据库自动创建目标 Schema）。
     *
     * @param dataSource 目标数据源
     * @param type 数据库类型
     * @param schema 目标 Schema 名称；不支持 Schema 时传 null
     * @return 本次实际执行的迁移脚本数量
     * @throws FlywayException 迁移校验或执行失败时抛出
     */
    fun migrate(dataSource: DataSource, type: DatabaseType, schema: String?): Int {
        val flyway = DatabaseSupport.buildFlyway(
            dataSource = dataSource,
            type = type,
            schema = schema,
            createSchemas = type.supportsSchema,
            ignorePendingOnValidate = false
        )
        return flyway.migrate().migrationsExecuted
    }

    /**
     * 校验固定路径 SQLite 目标文件及父目录状态，并按需创建 `{homeDir}/database` 目录。
     */
    private fun ensureSqliteDirectoryAndTarget() {
        val targetPath = DatabaseSupport.resolveSqliteDatabasePath(homeDirectoryInitializer.homeDir)
        if (Files.isDirectory(targetPath)) {
            throw FlywayException("SQLite database path '$targetPath' points to a directory")
        }
        if (Files.exists(targetPath) && !Files.isRegularFile(targetPath)) {
            throw FlywayException("SQLite database path '$targetPath' is not a regular file")
        }

        val parent = targetPath.parent
        if (parent != null) {
            if (Files.exists(parent) && !Files.isDirectory(parent)) {
                throw FlywayException("Parent path '$parent' for SQLite database is not a directory")
            }
            try {
                Files.createDirectories(parent)
            } catch (ex: IOException) {
                throw FlywayException("Could not create directory '$parent' for SQLite database: ${ex.message}", ex)
            }
        }
    }

    /**
     * 当目标数据库无法连接且错误为库不存在（`3D000`）时，连接维护库在非事务模式下自动创建空库。
     *
     * @param spec 目标数据库连接规格
     * @param targetDataSource 指向目标数据库的数据源
     * @throws FlywayException 无法创建目标数据库或连接维护库失败时抛出
     */
    private fun ensureDatabaseExists(spec: DatabaseConnectionSpec, targetDataSource: DataSource) {
        try {
            targetDataSource.connection.close()
            return
        } catch (ex: SQLException) {
            if (ex.sqlState != SQLSTATE_INVALID_CATALOG) {
                // 其他连接或认证问题留待后续流程或统一抛出
                throw FlywayException("Could not connect to database '${spec.database}': ${ex.message}", ex)
            }
        }

        val maintenanceDb = spec.type.maintenanceDatabase
            ?: throw FlywayException("Database type ${spec.type} does not define a maintenance database")
        if (spec.database.equals(maintenanceDb, ignoreCase = true)) {
            return
        }

        val maintenanceDataSource = DatabaseSupport.buildDriverDataSource(
            spec = spec.withDatabase(maintenanceDb),
            homeDir = homeDirectoryInitializer.homeDir,
            connectTimeoutSeconds = 5,
            socketTimeoutSeconds = 30
        )
        try {
            maintenanceDataSource.connection.use { conn ->
                conn.autoCommit = true
                val exists = conn.prepareStatement(
                    "SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_database WHERE datname = ?)"
                ).use { ps ->
                    ps.setString(1, spec.database)
                    ps.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
                }
                if (!exists) {
                    val quotedDb = DatabaseSupport.quoteIdentifier(spec.database)
                    try {
                        conn.createStatement().use { stmt ->
                            stmt.execute("CREATE DATABASE $quotedDb")
                        }
                    } catch (createEx: SQLException) {
                        if (createEx.sqlState != SQLSTATE_DUPLICATE_DATABASE) {
                            throw createEx
                        }
                    }
                }
            }
        } catch (ex: SQLException) {
            throw FlywayException("Could not create missing database '${spec.database}': ${ex.message}", ex)
        }
    }
}
