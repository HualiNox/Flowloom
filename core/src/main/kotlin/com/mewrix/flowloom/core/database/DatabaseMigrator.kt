package com.mewrix.flowloom.core.database

import org.springframework.stereotype.Service
import javax.sql.DataSource

/**
 * 负责执行 Flyway 数据库结构迁移的服务，用于引导确认阶段及运行期延迟初始化时的增量迁移。
 */
@Service
class DatabaseMigrator {
    /**
     * 使用瞬时结构化数据源对指定数据库配置执行 Flyway 迁移（必要时自动创建目标 Schema）。
     *
     * @param spec 目标数据库连接规格
     * @return 本次实际执行的迁移脚本数量
     * @throws IllegalArgumentException 连接规格参数非法时抛出
     * @throws org.flywaydb.core.api.FlywayException 迁移校验或执行失败时抛出
     */
    fun migrate(spec: DatabaseConnectionSpec): Int {
        val dataSource = DatabaseSupport.buildDriverDataSource(
            spec = spec,
            connectTimeoutSeconds = 5,
            socketTimeoutSeconds = 30
        )
        return migrate(dataSource, spec.type, spec.schema)
    }

    /**
     * 基于已有数据源执行 Flyway 迁移（必要时自动创建目标 Schema）。
     *
     * @param dataSource 目标数据源
     * @param type 数据库类型
     * @param schema 目标 Schema 名称
     * @return 本次实际执行的迁移脚本数量
     * @throws org.flywaydb.core.api.FlywayException 迁移校验或执行失败时抛出
     */
    fun migrate(dataSource: DataSource, type: DatabaseType, schema: String): Int {
        val flyway = DatabaseSupport.buildFlyway(
            dataSource = dataSource,
            type = type,
            schema = schema,
            createSchemas = true,
            ignorePendingOnValidate = false
        )
        return flyway.migrate().migrationsExecuted
    }
}
