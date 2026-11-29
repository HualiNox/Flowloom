package com.mewrix.flowloom.core

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

/**
 * Flowloom Core 应用入口。
 * 引导未完成时尚无可用数据库配置，因此排除 Spring Boot 默认的 DataSource 与 Flyway 自动装配，
 * 改为由 [com.mewrix.flowloom.core.database.DatabaseManager] 提供延迟初始化的数据库连接池。
 */
@SpringBootApplication(
    exclude = [
        DataSourceAutoConfiguration::class,
        DataSourceInitializationAutoConfiguration::class,
        FlywayAutoConfiguration::class
    ]
)
@ConfigurationPropertiesScan
@EnableScheduling
class FlowloomCoreApplication

/**
 * 启动 Flowloom Core 服务。
 *
 * @param args 命令行启动参数
 */
fun main(args: Array<String>) {
    runApplication<FlowloomCoreApplication>(*args)
}
