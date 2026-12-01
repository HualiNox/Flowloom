package com.mewrix.flowloom.core.database

import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.datasource.AbstractDataSource
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

/**
 * 延迟初始化的 Spring [DataSource] 代理。
 * 创建阶段不触发任何数据库连接，仅在真正调用 [getConnection] 时委托给 [DatabaseManager.getDataSource]。
 *
 * @param databaseManager 数据库连接池延迟初始化管理器
 */
class LazyDatabaseDataSource(
    private val databaseManager: DatabaseManager
) : AbstractDataSource() {
    /**
     * 获取数据库连接（必要时触发底层连接池延迟初始化）。
     *
     * @return JDBC [Connection]
     */
    override fun getConnection(): Connection =
        databaseManager.getDataSource().connection

    /**
     * 使用指定凭据获取数据库连接（必要时触发底层连接池延迟初始化）。
     *
     * @param username 数据库用户名
     * @param password 数据库密码
     * @return JDBC [Connection]
     */
    override fun getConnection(username: String?, password: String?): Connection =
        databaseManager.getDataSource().getConnection(username, password)
}

/**
 * 注册延迟初始化的 [DataSource] Bean 及 MyBatis-Plus 公共配置，
 * 使事务管理器与 Mapper 在无初始库配置时也能正常装配并在首次使用时连接数据库。
 */
@Configuration
class DatabaseConfiguration {
    /**
     * 创建延迟初始化的业务数据源代理。
     *
     * @param databaseManager 数据库连接池延迟初始化管理器
     * @return 延迟数据源代理 [DataSource]
     */
    @Bean
    fun dataSource(databaseManager: DatabaseManager): DataSource =
        LazyDatabaseDataSource(databaseManager)

    /**
     * 为 MyBatis-Plus 注册 PostgreSQL [UUID] 类型处理器。
     *
     * @return MyBatis 配置定制器
     */
    @Bean
    fun mybatisConfigurationCustomizer(): ConfigurationCustomizer =
        ConfigurationCustomizer { configuration ->
            configuration.typeHandlerRegistry.register(UUID::class.java, UuidTypeHandler())
        }
}
