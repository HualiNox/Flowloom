package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.storage.StorageException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * 管理实例信息。
 *
 * 启动时尝试加载已保存的实例配置；尚未持久化时只保存在内存中，
 * 确认引导时由 [persist] / [persistUrl] 写入。引导是否完成不记录在这里，以管理员凭据的重置标记为准。
 *
 * @param instanceConfigStore 实例配置持久化抽象
 */
@Service
class InstanceService(
    private val instanceConfigStore: InstanceConfigStore
) {
    private val log: Logger = LoggerFactory.getLogger(InstanceService::class.java)

    /** 启动时确定实例 ID，确认引导后会更新其中的对外 URL 并落盘 */
    @Volatile
    private var instanceConfig: InstanceConfig = loadOrCreateInstanceConfig()

    /**
     * 获取当前内存中的实例配置快照。
     *
     * @return 当前 [InstanceConfig]
     */
    fun snapshot(): InstanceConfig = instanceConfig

    /**
     * 持久化当前实例信息，由确认引导时调用，可重复调用。
     *
     * @throws StorageException 写入失败时抛出
     */
    @Synchronized
    fun persist() {
        instanceConfigStore.save(instanceConfig)
    }

    /**
     * 更新实例对外访问 URL 并立即持久化到存储；写入成功后同步更新内存快照。
     *
     * @param url 已校验并规范化的实例基础 URL
     * @throws StorageException 写入失败时抛出
     */
    @Synchronized
    fun persistUrl(url: String) {
        val updated = instanceConfig.copy(url = url)
        instanceConfigStore.save(updated)
        instanceConfig = updated
    }

    /**
     * 读取已保存的实例配置。内容损坏或格式非法时拒绝启动；
     * 尚未持久化时只在内存中新建，不写入存储。
     *
     * @return 加载或新建的 [InstanceConfig]
     * @throws IllegalStateException 读取存储失败时抛出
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
