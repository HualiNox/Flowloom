package com.mewrix.flowloom.core.storage.file

import com.mewrix.flowloom.core.database.DatabaseConfig
import com.mewrix.flowloom.core.database.DatabaseConfigStore
import org.springframework.stereotype.Component

/**
 * 基于本地 JSON 文件（`database/database.json`）的 [DatabaseConfigStore] 实现，
 * 限制仅当前系统所有者可读写（目录 700、文件 600）。
 *
 * @param fileService 底层本地文件读写服务
 */
@Component
class FileDatabaseConfigStore(
    private val fileService: FileService
) : DatabaseConfigStore {
    companion object {
        private const val DATABASE_CONFIG_PATH = "database/database.json"
    }

    /**
     * 检查数据库配置文件是否已存在。
     *
     * @return 文件存在返回 true，否则返回 false
     */
    override fun exists(): Boolean = fileService.exists(DATABASE_CONFIG_PATH)

    /**
     * 从本地 JSON 文件读取已保存的数据库配置。
     *
     * @return [DatabaseConfig]；文件不存在时返回 null
     * @throws com.mewrix.flowloom.core.storage.StorageException 读取或反序列化失败时抛出
     */
    override fun load(): DatabaseConfig? =
        fileService.loadFromJson<DatabaseConfig>(DATABASE_CONFIG_PATH)

    /**
     * 将数据库配置写入本地 JSON 文件，并限制目录（700）与文件（600）仅所有者可访问。
     *
     * @param config 待保存的数据库配置（密码已加密）
     * @throws com.mewrix.flowloom.core.storage.StorageException 写入或序列化失败时抛出
     */
    override fun save(config: DatabaseConfig) {
        fileService.saveToJson(DATABASE_CONFIG_PATH, config, ownerOnlyAccess = true)
    }
}
