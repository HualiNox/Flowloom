package com.mewrix.flowloom.core.storage.file

import com.mewrix.flowloom.core.storage.StorageException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.core.JacksonException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonTypeRef
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 读取 JSON 文件并反序列化为指定类型对象。
 *
 * @param T 目标反序列化类型
 * @param path 相对于 home 的文件路径
 * @return 反序列化后的对象；文件不存在时返回 null
 * @throws StorageException 读取或解析失败时抛出
 * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
 */
inline fun <reified T> FileService.loadFromJson(path: String): T? = loadFromJson(path, jacksonTypeRef<T>())

/**
 * 为本地文件持久化设施提供统一的文件读写、并发路径加锁、原子替换和权限控制能力。
 * 底层 I/O 与序列化异常统一包装为 [StorageException]，避免向业务层扩散。
 *
 * @property objectMapper 用于 JSON 序列化的 Jackson 映射器
 * @param homeDirectoryInitializer 数据目录初始化器，提供已校验的 home 根目录
 */
@Service
class FileService(
    homeDirectoryInitializer: HomeDirectoryInitializer,
    private val objectMapper: ObjectMapper
) {
    private val log: Logger = LoggerFactory.getLogger(FileService::class.java)
    private val rootDir: Path = homeDirectoryInitializer.homeDir

    // 同一进程内按规范化后的目标路径协调读写和删除，锁的范围是单个文件。
    private val pathLocks = ConcurrentHashMap<Path, ReentrantLock>()

    /**
     * 返回相对于 home 的路径对应的规范化绝对路径文本（仅用于日志或提示，不向调用方暴露 Path）。
     *
     * @param path 相对于 home 的路径
     * @return 规范化后的绝对路径字符串
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun describeLocation(path: String): String = resolveSafePath(path).toString()

    /**
     * 读取 JSON 文件并反序列化为对象。
     *
     * @param T 目标反序列化类型
     * @param path 相对于 home 的文件路径
     * @param typeRef Jackson 类型引用
     * @return 反序列化后的对象；文件不存在时返回 null
     * @throws StorageException 读取或解析失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun <T> loadFromJson(path: String, typeRef: TypeReference<T>): T? =
        readFile(path, "JSON") { target ->
            Files.newBufferedReader(target, Charsets.UTF_8).use { reader ->
                objectMapper.readValue(reader, typeRef)
            }
        }

    /**
     * 把对象序列化为 JSON 并写入文件，覆盖原有内容。写入失败时不会删除原文件。
     *
     * @param T 待序列化的对象类型
     * @param path 相对于 home 的文件路径
     * @param data 待持久化的数据对象
     * @param ownerOnlyAccess 为 true 时，文件权限设为 600，所在目录树（home 本身除外）设为 700
     * @throws StorageException 写入或序列化失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun <T> saveToJson(path: String, data: T, ownerOnlyAccess: Boolean = false) {
        writeFile(path, "JSON", ownerOnlyAccess) { tempFile ->
            objectMapper
                .writerWithDefaultPrettyPrinter()
                .writeValue(tempFile.toFile(), data)
        }
    }

    /**
     * 读取 UTF-8 文本文件内容。
     *
     * @param path 相对于 home 的文件路径
     * @return 文本内容；文件不存在时返回 null
     * @throws StorageException 读取失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun loadText(path: String): String? =
        readFile(path, "text") { target ->
            Files.readString(target, Charsets.UTF_8)
        }

    /**
     * 把字符串原样写入文本文件（UTF-8），覆盖原有内容。
     *
     * @param path 相对于 home 的文件路径
     * @param content 要写入的文本内容
     * @param ownerOnlyAccess 为 true 时，文件权限设为 600，所在目录树（home 本身除外）设为 700，
     *                        只有当前系统用户能访问；Windows 等不支持 POSIX 权限的系统会跳过这一步
     * @throws StorageException 写入失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun saveToText(path: String, content: String, ownerOnlyAccess: Boolean = false) {
        writeFile(path, "text", ownerOnlyAccess) { tempFile ->
            Files.writeString(tempFile, content, Charsets.UTF_8)
        }
    }

    /**
     * 读取原始字节文件内容。
     *
     * @param path 相对于 home 的文件路径
     * @return 字节数组；文件不存在时返回 null
     * @throws StorageException 读取失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun loadBytes(path: String): ByteArray? =
        readFile(path, "bytes") { target ->
            Files.readAllBytes(target)
        }

    /**
     * 把原始字节数组写入文件，覆盖原有内容。
     *
     * @param path 相对于 home 的文件路径
     * @param content 要写入的字节数组
     * @param ownerOnlyAccess 为 true 时，文件权限设为 600，所在目录树（home 本身除外）设为 700
     * @throws StorageException 写入失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun saveToBytes(path: String, content: ByteArray, ownerOnlyAccess: Boolean = false) {
        writeFile(path, "bytes", ownerOnlyAccess) { tempFile ->
            Files.write(tempFile, content)
        }
    }

    /**
     * 检查文件是否存在。
     *
     * @param path 相对于 home 的路径
     * @return 文件存在返回 true，否则返回 false
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun exists(path: String): Boolean {
        val target = resolveSafePath(path)
        return Files.exists(target)
    }

    /**
     * 删除文件或空目录。
     *
     * @param path 相对于 home 的路径
     * @return 文件存在并删除成功返回 true，否则返回 false
     * @throws StorageException 删除失败时抛出
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    fun delete(path: String): Boolean {
        val target = resolveSafePath(path)
        val lock = lockFor(target)
        return lock.withLock {
            try {
                Files.deleteIfExists(target)
            } catch (ex: IOException) {
                throw StorageException("Could not delete file: $target", ex)
            }
        }
    }

    /**
     * 在路径锁保护下读取文件，并将底层 I/O 与序列化异常包装为 [StorageException]。
     *
     * @param T 读取结果类型
     * @param path 相对于 home 的文件路径
     * @param kind 文件内容类型描述，用于异常信息
     * @param read 实际执行读取的回调，入参为规范化后的目标路径
     * @return 读取结果；文件不存在时返回 null
     * @throws StorageException 读取或解析失败时抛出
     */
    private fun <T> readFile(path: String, kind: String, read: (target: Path) -> T): T? {
        val target = resolveSafePath(path)
        if (!Files.exists(target)) {
            return null
        }

        return lockFor(target).withLock {
            if (!Files.exists(target)) {
                // 等待锁期间，另一个线程可能已删除文件。
                return@withLock null
            }
            try {
                read(target)
            } catch (ex: IOException) {
                throw StorageException("Could not read $kind file: $target", ex)
            } catch (ex: JacksonException) {
                throw StorageException("Could not parse $kind file: $target", ex)
            }
        }
    }

    /**
     * 校验路径并写入临时文件，再将底层 I/O 与序列化异常包装为 [StorageException]。
     *
     * @param path 相对于 home 的文件路径
     * @param kind 文件内容类型描述，用于异常信息
     * @param ownerOnlyAccess 为 true 时限制目录（700）与文件（600）仅所有者可访问
     * @param writeContent 接收临时文件路径，负责写入文件内容
     * @throws StorageException 写入或序列化失败时抛出
     */
    private fun writeFile(
        path: String,
        kind: String,
        ownerOnlyAccess: Boolean,
        writeContent: (tempFile: Path) -> Unit
    ) {
        val target = resolveSafePath(path)
        try {
            writeViaTempFile(target, ownerOnlyAccess, writeContent)
        } catch (ex: IOException) {
            throw StorageException("Could not write $kind file: $target", ex)
        } catch (ex: JacksonException) {
            throw StorageException("Could not serialize $kind file: $target", ex)
        }
    }

    /**
     * 先把内容写进同目录下的临时文件，写完后再改名覆盖目标文件。
     * 写入临时文件失败时不会开始替换。替换优先使用原子移动，
     * 文件系统不支持原子移动时退回普通移动。
     *
     * @param target 目标文件的规范化绝对路径
     * @param ownerOnlyAccess 为 true 时限制目录（700）与文件（600）仅所有者可访问
     * @param writeContent 接收临时文件路径，负责把内容写进去
     */
    private fun writeViaTempFile(
        target: Path,
        ownerOnlyAccess: Boolean = false,
        writeContent: (tempFile: Path) -> Unit
    ) {
        lockFor(target).withLock {
            val parentDir = target.parent ?: rootDir
            Files.createDirectories(parentDir)
            if (ownerOnlyAccess) {
                restrictDirectoriesUpToHome(parentDir)
            }

            val tempFile = Files.createTempFile(parentDir, ".${target.fileName}.", ".tmp")
            try {
                writeContent(tempFile)
                if (ownerOnlyAccess) {
                    setOwnerOnlyPermissions(tempFile, isDirectory = false)
                }
                moveReplacingTarget(tempFile, target)
            } finally {
                Files.deleteIfExists(tempFile)
            }
        }
    }

    /**
     * 从目标父目录向上到 home 下的第一级目录为止，依次设为 rwx------（700），避免多级新建目录权限过宽。
     *
     * @param startDir 起始父目录路径
     */
    private fun restrictDirectoriesUpToHome(startDir: Path) {
        var dir: Path? = startDir
        while (dir != null && dir != rootDir && dir.startsWith(rootDir)) {
            setOwnerOnlyPermissions(dir, isDirectory = true)
            dir = dir.parent
        }
    }

    /**
     * 将目录设为 rwx------（700），或将文件设为 rw-------（600）。
     *
     * @param path 目标文件或目录路径
     * @param isDirectory 为 true 时按目录设置权限，否则按普通文件设置权限
     */
    private fun setOwnerOnlyPermissions(path: Path, isDirectory: Boolean) {
        try {
            Files.setPosixFilePermissions(
                path,
                PosixFilePermissions.fromString(if (isDirectory) "rwx------" else "rw-------")
            )
        } catch (ex: UnsupportedOperationException) {
            log.debug("File system does not support POSIX permissions, skip setting owner-only access on {}", path)
        }
    }

    /**
     * 把相对于 home 的路径转成规范化的绝对路径。
     * 检查只针对路径文本，不解析符号链接，调用方应传入受信任的内部路径。
     *
     * @param relativePath 相对于 home 的路径
     * @return 规范化的绝对路径
     * @throws IllegalArgumentException 路径为空、为绝对路径或逃逸出 home 目录时抛出
     */
    private fun resolveSafePath(relativePath: String): Path {
        val cleaned = relativePath.trim()
        require(cleaned.isNotEmpty()) {
            "Relative path must not be blank"
        }

        val candidate = Path.of(cleaned)
        require(!candidate.isAbsolute) {
            "Path must be relative to homeDir: $relativePath"
        }

        val resolved = rootDir.resolve(candidate).normalize()
        require(resolved.startsWith(rootDir) && resolved != rootDir) {
            "Path escapes homeDir directory: $relativePath"
        }

        return resolved
    }

    /**
     * 获取指定路径的锁对象，确保同一进程内对同一文件的读写和删除操作串行化。
     *
     * @param target 目标文件的绝对路径
     * @return 锁对象
     */
    private fun lockFor(target: Path): ReentrantLock =
        pathLocks.computeIfAbsent(target) {
            ReentrantLock()
        }

    /**
     * 尝试原子移动文件，失败时退回普通移动。
     *
     * @param source 源文件路径
     * @param target 目标文件路径
     */
    private fun moveReplacingTarget(source: Path, target: Path) {
        try {
            Files.move(
                source,
                target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (ex: AtomicMoveNotSupportedException) {
            log.warn("Atomic move not supported, falling back to non-atomic move for $source -> $target", ex)
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
