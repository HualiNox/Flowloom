package com.mewrix.flowloom.core.database

import com.mewrix.flowloom.core.crypto.SecretChannelManager
import com.mewrix.flowloom.core.crypto.SecretChannelSpec
import com.mewrix.flowloom.core.storage.file.HomeDirectoryInitializer
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import jakarta.annotation.PreDestroy
import org.springframework.stereotype.Component
import java.util.concurrent.locks.ReentrantLock
import javax.sql.DataSource
import kotlin.concurrent.withLock

/**
 * 数据库连接池实例管理器，负责在应用运行期**延迟初始化**业务数据源（HikariCP）。
 *
 * 构造方法不执行任何数据库连接或配置读取，使引导未完成时应用能够正常启动；
 * 仅在首次通过 [getDataSource] 获取连接时读取加密持久化配置、按需解密凭据、执行增量 Flyway 迁移并构建连接池。
 * 对 SQLite 强制采用单写入连接池（`maximumPoolSize = 1`）并开启 WAL 与外键约束，防止并发写锁定。
 *
 * @param databaseConfigStore 数据库配置持久化抽象
 * @param secretChannelManager 信封加密通道管理器，用于解密数据库密码
 * @param databaseMigrator Flyway 迁移执行器，用于在运行期初始化时确保脚本为最新版本
 * @param homeDirectoryInitializer Flowloom 数据根目录初始化器，用于解析相对路径 SQLite 文件
 */
@Component
class DatabaseManager(
    private val databaseConfigStore: DatabaseConfigStore,
    private val secretChannelManager: SecretChannelManager,
    private val databaseMigrator: DatabaseMigrator,
    private val homeDirectoryInitializer: HomeDirectoryInitializer
) {
    private val initLock = ReentrantLock()

    @Volatile
    private var cachedDataSource: HikariDataSource? = null

    /**
     * 判断数据库配置是否已落盘存在。
     *
     * @return 已存在持久化配置返回 true，否则返回 false
     */
    fun isConfigured(): Boolean = databaseConfigStore.exists()

    /**
     * 判断运行期数据库连接池是否已完成延迟初始化。
     *
     * @return 连接池已创建且可用返回 true，否则返回 false
     */
    fun isInitialized(): Boolean = cachedDataSource != null

    /**
     * 获取或延迟初始化业务 [DataSource]。
     * 线程安全，多次调用复用同一个 HikariCP 连接池实例。
     *
     * @return 已就绪的业务 [DataSource]
     * @throws IllegalStateException 数据库尚未配置完成时抛出
     * @throws IllegalArgumentException 持久化连接参数非法时抛出
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取持久化配置失败时抛出
     * @throws com.mewrix.flowloom.core.crypto.CryptoException 解密数据库密码失败时抛出
     * @throws org.flywaydb.core.api.FlywayException 增量数据库迁移失败时抛出
     */
    fun getDataSource(): DataSource {
        cachedDataSource?.let { return it }

        return initLock.withLock {
            cachedDataSource?.let { return@withLock it }

            val config = databaseConfigStore.load()
                ?: throw IllegalStateException("Database is not configured yet")
            val plainPassword = if (config.type.supportsCredentials && config.encryptedPassword.isNotEmpty()) {
                secretChannelManager
                    .getChannel(SecretChannelSpec.DATABASE)
                    .decryptText(config.encryptedPassword)
            } else {
                ""
            }

            val spec = config.toConnectionSpec(plainPassword)
            val driverDataSource = DatabaseSupport.buildDriverDataSource(
                spec = spec,
                homeDir = homeDirectoryInitializer.homeDir,
                connectTimeoutSeconds = 10,
                socketTimeoutSeconds = 30,
                includeCurrentSchema = true,
                enableWal = spec.type == DatabaseType.SQLITE
            )

            // SQLite 使用单连接池（maximumPoolSize = 1）时，先通过非池化数据源完成增量迁移，
            // 避免 Flyway 在需要多连接时受限于池大小造成等待超时。
            databaseMigrator.migrate(driverDataSource, spec.type, spec.schema)

            val hikariConfig = HikariConfig().apply {
                poolName = "flowloom-db-pool"
                dataSource = driverDataSource
                maximumPoolSize = if (spec.type == DatabaseType.SQLITE) 1 else 10
                minimumIdle = 1
                connectionTimeout = 10_000
                initializationFailTimeout = 5_000
            }

            val dataSource = HikariDataSource(hikariConfig)
            cachedDataSource = dataSource
            dataSource
        }
    }

    /**
     * 应用关闭时释放已初始化的连接池资源；若从未初始化则静默跳过。
     */
    @PreDestroy
    fun close() {
        initLock.withLock {
            val current = cachedDataSource ?: return
            cachedDataSource = null
            runCatching { current.close() }
        }
    }
}
