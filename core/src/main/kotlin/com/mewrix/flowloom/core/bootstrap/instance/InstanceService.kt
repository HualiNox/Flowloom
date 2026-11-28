package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.storage.StorageException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * 管理实例信息。
 *
 * 启动时尝试加载已保存的实例配置；尚未持久化时只保存在内存中，
 * 确认引导时由 [persist] 写入。引导是否完成不记录在这里，以管理员凭据的重置标记为准。
 */
@Service
class InstanceService(
    private val instanceConfigStore: InstanceConfigStore
) {
    private val log: Logger = LoggerFactory.getLogger(InstanceService::class.java)

    /** 启动时确定后不再变化：读到已保存配置就沿用，否则在内存中新建，等 [persist] 时才落盘 */
    private val instanceConfig: InstanceConfig = loadOrCreateInstanceConfig()

    fun snapshot(): InstanceConfig = instanceConfig

    /**
     * 持久化实例信息，由确认引导时调用，可重复调用。
     * 失败时抛出 [StorageException]。
     */
    fun persist() {
        instanceConfigStore.save(instanceConfig)
    }

    /**
     * 读取已保存的实例配置。内容损坏或格式非法时拒绝启动；
     * 尚未持久化时只在内存中新建，不写入存储。
     */
    private fun loadOrCreateInstanceConfig(): InstanceConfig =
        try {
            instanceConfigStore.load() ?: InstanceConfig.createDefault()
        } catch (ex: StorageException) {
            log.error("Failed to load instance configuration", ex)
            throw IllegalStateException(
                "Failed to read instance configuration (${ex.message}). " +
                        "Please check the configuration content or remove it to let Flowloom create a new one.",
                ex
            )
        }
}
