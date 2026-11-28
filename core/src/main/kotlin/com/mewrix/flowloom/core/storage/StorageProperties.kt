package com.mewrix.flowloom.core.storage

import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * 存储目录相关的启动配置项，由 Spring Boot 从命令行参数（如 `--flowloom.launch.home`）、
 * 环境变量（`FLOWLOOM_LAUNCH_HOME`）或配置文件自动绑定。
 */
@ConfigurationProperties(prefix = "flowloom.launch")
data class StorageProperties(
    /** Flowloom 数据目录（home），未配置时默认使用 ./.flowloom */
    val home: String? = null
) {
    companion object {
        private val log = LoggerFactory.getLogger(StorageProperties::class.java)
        private const val HOME_OPTION = "flowloom.launch.home"
        private const val DEFAULT_HOME = "./.flowloom"
    }

    init {
        if (home != null) {
            require(home.isNotBlank()) { "$HOME_OPTION must not be blank" }
        }
    }

    /**
     * 返回实际生效的 home 目录配置值；未配置时记录警告并回退到默认值。
     */
    fun resolveHome(): String =
        home ?: DEFAULT_HOME.also {
            log.warn("{} is not set, using default: {}", HOME_OPTION, it)
        }
}
