package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.crypto.SecretChannelManager
import com.mewrix.flowloom.core.crypto.SecretChannelSpec
import com.mewrix.flowloom.core.execution.ExecutionErrorCode
import com.mewrix.flowloom.core.execution.ExecutionException
import com.mewrix.flowloom.core.execution.dto.WorkflowSecretItemDto
import com.mewrix.flowloom.core.storage.file.FileService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.module.kotlin.jacksonTypeRef
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 工作流加密密钥库服务：
 * - 复用 Core 的 [SecretChannelManager]（AES-256-GCM 信封加密，AAD 绑定密钥名称）加密所有密钥明文；
 * - 持久化至 `workflows/secrets.json`（仅所有者可读写）；
 * - 管理接口仅暴露密钥名称与更新时间，绝不向前端回传明文值。
 */
@Service
class WorkflowSecretService(
    private val fileService: FileService,
    private val secretChannelManager: SecretChannelManager,
    private val hostProperties: WorkflowHostProperties
) {
    private val log = LoggerFactory.getLogger(WorkflowSecretService::class.java)
    private val lock = ReentrantLock()
    private var loaded = false
    private val records = LinkedHashMap<String, EncryptedSecretRecord>()

    data class EncryptedSecretRecord(
        val ciphertext: String = "",
        val updatedAt: String = ""
    )

    fun listSecrets(): List<WorkflowSecretItemDto> =
        lock.withLock {
            ensureLoadedLocked()
            records.entries
                .sortedBy { it.key }
                .map { (name, rec) ->
                    WorkflowSecretItemDto(name = name, updatedAt = rec.updatedAt.ifBlank { null })
                }
        }

    fun listSecretNames(): List<String> =
        lock.withLock {
            ensureLoadedLocked()
            records.keys.sorted()
        }

    fun hasSecret(name: String): Boolean {
        val cleanName = name.trim()
        if (!NAME_REGEX.matches(cleanName)) {
            return false
        }
        return lock.withLock {
            ensureLoadedLocked()
            records.containsKey(cleanName)
        }
    }

    fun getSecretValue(name: String): String? {
        val cleanName = name.trim()
        if (!NAME_REGEX.matches(cleanName)) {
            return null
        }
        val encrypted = lock.withLock {
            ensureLoadedLocked()
            records[cleanName]?.ciphertext
        } ?: return null

        val channel = secretChannelManager.getChannel(SecretChannelSpec.WORKFLOW_SECRETS)
        return channel.decryptText(encrypted, context = cleanName)
    }

    fun putSecret(name: String, value: String): WorkflowSecretItemDto {
        val cleanName = validateSecretName(name)
        val valueBytes = value.toByteArray(StandardCharsets.UTF_8)
        if (valueBytes.isEmpty()) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_SECRET,
                "Secret value must not be empty"
            )
        }
        val maxBytes = hostProperties.secrets.maxValueBytes
        if (valueBytes.size > maxBytes) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_SECRET,
                "Secret value exceeds maximum size ($maxBytes bytes)"
            )
        }

        val channel = secretChannelManager.getChannel(SecretChannelSpec.WORKFLOW_SECRETS)
        val ciphertext = channel.encryptText(value, context = cleanName)
        val now = Instant.now().toString()

        return lock.withLock {
            ensureLoadedLocked()
            if (!records.containsKey(cleanName) && records.size >= hostProperties.secrets.maxSecrets) {
                throw ExecutionException(
                    ExecutionErrorCode.INVALID_SECRET,
                    "Maximum number of secrets reached (${hostProperties.secrets.maxSecrets})"
                )
            }
            records[cleanName] = EncryptedSecretRecord(ciphertext = ciphertext, updatedAt = now)
            persistLocked()
            WorkflowSecretItemDto(name = cleanName, updatedAt = now)
        }
    }

    fun deleteSecret(name: String) {
        val cleanName = validateSecretName(name)
        lock.withLock {
            ensureLoadedLocked()
            val removed = records.remove(cleanName)
                ?: throw ExecutionException(
                    ExecutionErrorCode.SECRET_NOT_FOUND,
                    "Workflow secret not found: $cleanName"
                )

            @Suppress("UNUSED_VARIABLE")
            val ignored = removed
            persistLocked()
        }
    }

    private fun validateSecretName(raw: String): String {
        val clean = raw.trim()
        if (!NAME_REGEX.matches(clean)) {
            throw ExecutionException(
                ExecutionErrorCode.INVALID_SECRET,
                "Secret name must match ^[A-Za-z][A-Za-z0-9_.-]{0,63}$"
            )
        }
        return clean
    }

    private fun ensureLoadedLocked() {
        if (loaded) {
            return
        }
        loaded = true
        val raw = runCatching {
            fileService.loadFromJson(STORE_PATH, jacksonTypeRef<Map<String, EncryptedSecretRecord>>())
        }.onFailure { ex ->
            log.warn("Failed to load workflow secrets from '{}': {}", STORE_PATH, ex.message)
        }.getOrNull() ?: return

        records.putAll(raw)
    }

    private fun persistLocked() {
        fileService.saveToJson(STORE_PATH, records, ownerOnlyAccess = true)
    }

    companion object {
        private const val STORE_PATH = "workflows/secrets.json"
        private val NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_.-]{0,63}$")
    }
}
