package com.mewrix.flowloom.core.storage.file

import com.mewrix.flowloom.core.bootstrap.instance.InstanceConfig
import com.mewrix.flowloom.core.bootstrap.instance.InstanceConfigStore
import com.mewrix.flowloom.core.storage.StorageException
import org.springframework.stereotype.Component

/**
 * 基于本地 JSON 文件（instance/instance.json）的 [InstanceConfigStore] 实现。
 */
@Component
class FileInstanceConfigStore(
    private val fileService: FileService
) : InstanceConfigStore {
    companion object {
        private const val INSTANCE_CONFIG_PATH = "instance/instance.json"
    }

    override fun load(): InstanceConfig? {
        val loaded = fileService.loadFromJson<InstanceConfig>(INSTANCE_CONFIG_PATH)
        if (loaded != null) {
            return loaded
        }
        if (!fileService.exists(INSTANCE_CONFIG_PATH)) {
            return null
        }
        throw StorageException(
            "Cannot read instance configuration at ${fileService.describeLocation(INSTANCE_CONFIG_PATH)}. " +
                    "Expected a configuration object."
        )
    }

    override fun save(config: InstanceConfig) {
        fileService.saveToJson(INSTANCE_CONFIG_PATH, config)
    }
}
