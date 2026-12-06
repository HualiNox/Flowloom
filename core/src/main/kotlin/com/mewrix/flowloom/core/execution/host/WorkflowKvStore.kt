package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.storage.file.FileService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonTypeRef
import java.nio.charset.StandardCharsets
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 按工作流（`taskId`）隔离的持久化键值存储，底层通过 [FileService] 原子写入 `workflows/kv-store.json`。
 */
@Service
class WorkflowKvStore(
    private val fileService: FileService,
    private val objectMapper: ObjectMapper,
    private val hostProperties: WorkflowHostProperties
) {
    private val log = LoggerFactory.getLogger(WorkflowKvStore::class.java)
    private val lock = ReentrantLock()
    private var loaded = false
    private val namespaces = LinkedHashMap<String, LinkedHashMap<String, KvRecord>>()

    data class KvRecord(
        val value: Any? = null,
        val expiresAtEpochMs: Long? = null,
        val updatedAtEpochMs: Long = 0L
    )

    fun get(taskId: String, key: String): Any? {
        val cleanKey = validateKey(key)
        return lock.withLock {
            ensureLoadedLocked()
            val ns = namespaces[taskId] ?: return@withLock null
            val rec = ns[cleanKey] ?: return@withLock null
            if (isExpired(rec, System.currentTimeMillis())) {
                ns.remove(cleanKey)
                persistLocked()
                return@withLock null
            }
            rec.value
        }
    }

    fun set(taskId: String, key: String, value: Any?, ttlMs: Long? = null) {
        val cleanKey = validateKey(key)
        if (ttlMs != null && ttlMs <= 0L) {
            delete(taskId, cleanKey)
            return
        }
        val serializedSize = objectMapper.writeValueAsString(value).toByteArray(StandardCharsets.UTF_8).size
        val maxBytes = hostProperties.kv.maxValueBytes
        if (serializedSize > maxBytes) {
            throw IllegalArgumentException("KV value for '$cleanKey' exceeds max size ($maxBytes bytes)")
        }

        lock.withLock {
            ensureLoadedLocked()
            val now = System.currentTimeMillis()
            val ns = namespaces.computeIfAbsent(taskId) { LinkedHashMap() }
            pruneExpiredLocked(ns, now)
            if (!ns.containsKey(cleanKey) && ns.size >= hostProperties.kv.maxKeysPerWorkflow) {
                throw IllegalStateException(
                    "KV key count limit reached (${hostProperties.kv.maxKeysPerWorkflow}) for workflow '$taskId'"
                )
            }
            val expiresAt = ttlMs?.let { now + it }
            ns[cleanKey] = KvRecord(value = value, expiresAtEpochMs = expiresAt, updatedAtEpochMs = now)
            persistLocked()
        }
    }

    fun delete(taskId: String, key: String): Boolean {
        val cleanKey = validateKey(key)
        return lock.withLock {
            ensureLoadedLocked()
            val ns = namespaces[taskId] ?: return@withLock false
            val removed = ns.remove(cleanKey) != null
            if (removed) {
                if (ns.isEmpty()) {
                    namespaces.remove(taskId)
                }
                persistLocked()
            }
            removed
        }
    }

    fun has(taskId: String, key: String): Boolean {
        val cleanKey = validateKey(key)
        return lock.withLock {
            ensureLoadedLocked()
            val ns = namespaces[taskId] ?: return@withLock false
            val rec = ns[cleanKey] ?: return@withLock false
            if (isExpired(rec, System.currentTimeMillis())) {
                ns.remove(cleanKey)
                persistLocked()
                return@withLock false
            }
            true
        }
    }

    fun keys(taskId: String, prefix: String? = null): List<String> {
        return lock.withLock {
            ensureLoadedLocked()
            val ns = namespaces[taskId] ?: return@withLock emptyList()
            val now = System.currentTimeMillis()
            if (pruneExpiredLocked(ns, now)) {
                persistLocked()
            }
            val filter = prefix?.takeIf { it.isNotEmpty() }
            ns.keys
                .filter { filter == null || it.startsWith(filter) }
                .sorted()
        }
    }

    fun increment(taskId: String, key: String, delta: Double = 1.0): Number {
        val cleanKey = validateKey(key)
        require(delta.isFinite()) { "kv.increment delta must be a finite number" }
        return lock.withLock {
            ensureLoadedLocked()
            val now = System.currentTimeMillis()
            val ns = namespaces.computeIfAbsent(taskId) { LinkedHashMap() }
            pruneExpiredLocked(ns, now)
            val existing = ns[cleanKey]
            val currentVal = when (val raw = existing?.value) {
                null -> 0.0
                is Number -> raw.toDouble()
                else -> throw IllegalStateException("KV key '$cleanKey' is not numeric")
            }
            if (existing == null && ns.size >= hostProperties.kv.maxKeysPerWorkflow) {
                throw IllegalStateException(
                    "KV key count limit reached (${hostProperties.kv.maxKeysPerWorkflow}) for workflow '$taskId'"
                )
            }
            val next = currentVal + delta
            val normalized: Number = if (next.isFinite() && next.toLong().toDouble() == next) {
                next.toLong()
            } else {
                next
            }
            ns[cleanKey] = KvRecord(
                value = normalized,
                expiresAtEpochMs = existing?.expiresAtEpochMs,
                updatedAtEpochMs = now
            )
            persistLocked()
            normalized
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) {
            return
        }
        loaded = true
        val raw = runCatching {
            fileService.loadFromJson(STORE_PATH, jacksonTypeRef<Map<String, Map<String, KvRecord>>>())
        }.onFailure { ex ->
            log.warn("Failed to load workflow KV store from '{}': {}", STORE_PATH, ex.message)
        }.getOrNull() ?: return

        for ((taskId, entries) in raw) {
            val map = LinkedHashMap<String, KvRecord>(entries.size)
            map.putAll(entries)
            namespaces[taskId] = map
        }
    }

    private fun persistLocked() {
        fileService.saveToJson(STORE_PATH, namespaces)
    }

    private fun pruneExpiredLocked(ns: MutableMap<String, KvRecord>, now: Long): Boolean {
        val expiredKeys = ns.entries.filter { isExpired(it.value, now) }.map { it.key }
        expiredKeys.forEach { ns.remove(it) }
        return expiredKeys.isNotEmpty()
    }

    private fun isExpired(rec: KvRecord, now: Long): Boolean =
        rec.expiresAtEpochMs != null && rec.expiresAtEpochMs <= now

    private fun validateKey(key: String): String {
        val trimmed = key.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= MAX_KEY_LENGTH) {
            "KV key must be 1..$MAX_KEY_LENGTH characters"
        }
        return trimmed
    }

    companion object {
        private const val STORE_PATH = "workflows/kv-store.json"
        private const val MAX_KEY_LENGTH = 128
    }
}
