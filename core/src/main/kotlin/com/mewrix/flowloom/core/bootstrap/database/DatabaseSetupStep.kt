package com.mewrix.flowloom.core.bootstrap.database

import com.mewrix.flowloom.core.bootstrap.step.SetupStep
import com.mewrix.flowloom.core.crypto.CryptoException
import com.mewrix.flowloom.core.crypto.SecretChannelManager
import com.mewrix.flowloom.core.crypto.SecretChannelSpec
import com.mewrix.flowloom.core.database.DatabaseConfigStore
import com.mewrix.flowloom.core.database.DatabaseMigrator
import com.mewrix.flowloom.core.storage.StorageException
import org.flywaydb.core.api.FlywayException
import org.springframework.stereotype.Component

/**
 * 数据库引导配置步骤。
 *
 * 在确认引导（`confirm`）阶段执行：按需解密密码并执行数据库按需创建与 Flyway 结构迁移，
 * 迁移成功后再将配置持久化到 [DatabaseConfigStore]。
 * 因为运行期连接池支持延迟初始化，本步骤确认后无需重启服务即可生效（[requiresRestart] 为 false）。
 *
 * @param databaseConfigStore 数据库配置持久化抽象
 * @param databaseMigrator Flyway 数据库迁移执行器
 * @param secretChannelManager 信封加密通道管理器，用于在迁移时临时解密密码
 */
@Component
class DatabaseSetupStep(
    private val databaseConfigStore: DatabaseConfigStore,
    private val databaseMigrator: DatabaseMigrator,
    private val secretChannelManager: SecretChannelManager
) : SetupStep<DatabaseDraft> {
    override val id: String = "database"
    override val order: Int = 10
    override val requiresRestart: Boolean = false

    /**
     * 检查数据库持久化配置是否已存在。
     *
     * @return 配置已存在返回 true，否则返回 false
     */
    override fun isConfigured(): Boolean = databaseConfigStore.exists()

    /**
     * 返回供状态快照接口展示的脱敏草稿摘要。
     *
     * @param draft 内存中的数据库配置草稿
     * @return 脱敏后的 [DatabaseDraftSummary]
     */
    override fun summarize(draft: DatabaseDraft): Any = draft.toSummary()

    /**
     * 确认引导时执行按需建库与 Flyway 迁移，并持久化加密后的数据库配置。
     * 任一环节失败时统一抛出 [StorageException]，使引导流程回退到编辑阶段并保留草稿。
     *
     * @param draft 内存中的数据库配置草稿
     * @throws StorageException 解密、建库、迁移或持久化失败时抛出
     */
    override fun commit(draft: DatabaseDraft) {
        val config = draft.toDatabaseConfig()
        val spec = try {
            val plainPassword = if (config.type.supportsCredentials && config.encryptedPassword.isNotEmpty()) {
                secretChannelManager
                    .getChannel(SecretChannelSpec.DATABASE)
                    .decryptText(config.encryptedPassword)
            } else {
                ""
            }
            config.toConnectionSpec(plainPassword, createIfMissing = draft.createIfMissing)
        } catch (ex: CryptoException) {
            throw StorageException("Could not decrypt database credentials for bootstrap commit", ex)
        }

        try {
            databaseMigrator.migrate(spec)
        } catch (ex: FlywayException) {
            throw StorageException("Database migration failed during bootstrap commit", ex)
        } catch (ex: IllegalArgumentException) {
            throw StorageException("Invalid database configuration during bootstrap commit", ex)
        }

        databaseConfigStore.save(config)
    }
}
