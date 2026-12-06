package com.mewrix.flowloom.core.bootstrap.database

import com.mewrix.flowloom.core.bootstrap.BootstrapErrorCode
import com.mewrix.flowloom.core.bootstrap.BootstrapPhase
import com.mewrix.flowloom.core.bootstrap.BootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.request.DatabaseConfigRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.DatabaseCheckItemResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.DatabaseTestResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.GetStatusResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.SqliteInspectionResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.SupportedDatabaseDescriptor
import com.mewrix.flowloom.core.bootstrap.dto.response.SupportedDatabasesResponse
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.codec.EncodingSupport
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.common.service.I18nService
import com.mewrix.flowloom.core.crypto.CryptoException
import com.mewrix.flowloom.core.crypto.SecretChannelManager
import com.mewrix.flowloom.core.crypto.SecretChannelSpec
import com.mewrix.flowloom.core.database.DatabaseConnectionSpec
import com.mewrix.flowloom.core.database.DatabaseErrorCode
import com.mewrix.flowloom.core.database.DatabaseProbeService
import com.mewrix.flowloom.core.database.DatabaseSslMode
import com.mewrix.flowloom.core.database.DatabaseSupport
import com.mewrix.flowloom.core.database.DatabaseType
import com.mewrix.flowloom.core.storage.file.HomeDirectoryInitializer
import org.springframework.stereotype.Service
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 数据库引导业务服务，负责提供受支持的数据库目录、执行连接与存储状态预检，
 * 并在预检通过后将加密配置保存为引导草稿。
 *
 * @param bootstrapService 引导流程管理服务
 * @param databaseSetupStep 数据库引导步骤定义
 * @param databaseProbeService 数据库连通性、权限与空库/迁移预检服务
 * @param secretChannelManager 信封加密通道管理器，用于在保存草稿时立即加密密码
 * @param i18nService 国际化消息解析服务
 * @param homeDirectoryInitializer Flowloom 数据根目录初始化器，用于解析固定 SQLite 文件路径
 */
@Service
class DatabaseBootstrapService(
    private val bootstrapService: BootstrapService,
    private val databaseSetupStep: DatabaseSetupStep,
    private val databaseProbeService: DatabaseProbeService,
    private val secretChannelManager: SecretChannelManager,
    private val i18nService: I18nService,
    private val homeDirectoryInitializer: HomeDirectoryInitializer
) {
    companion object {
        private const val PASSWORD_PLACEHOLDER_PREFIX = "__flowloom_saved_"
        private const val PASSWORD_PLACEHOLDER_BYTES = 18
    }

    private val secureRandom = SecureRandom()

    /**
     * 获取当前系统支持的数据库类型列表及其默认元数据。
     *
     * @return [SupportedDatabasesResponse]
     */
    fun supportedDatabases(): SupportedDatabasesResponse {
        val sqlitePath = DatabaseSupport.resolveSqliteDatabasePath(homeDirectoryInitializer.homeDir).toString()
        return SupportedDatabasesResponse(
            databases = DatabaseType.entries.map { type ->
                SupportedDatabaseDescriptor(
                    type = type,
                    displayName = type.displayName,
                    defaultPort = type.defaultPort,
                    defaultSchema = type.defaultSchema,
                    supportsNetwork = type.supportsNetwork,
                    supportsCredentials = type.supportsCredentials,
                    supportsSchema = type.supportsSchema,
                    supportsCustomDatabase = type.supportsCustomDatabase,
                    supportsCreateIfMissing = type.supportsCreateIfMissing,
                    fixedDatabasePath = if (type == DatabaseType.SQLITE) sqlitePath else null,
                    minimumMajorVersion = type.minimumMajorVersion,
                    sslModes = type.supportedSslModes
                )
            }
        )
    }

    /**
     * 对数据库连接配置执行无副作用预检。
     * - PostgreSQL 返回连通性、权限与空库/迁移预检结果；
     * - SQLite 返回固定路径（`{homeDir}/database/flowloom.db`）的权限、存在性与已有数据状态。
     * 若请求传入的密码与当前引导草稿的占位密码匹配，则自动复用草稿中的已加密密码进行探测。
     *
     * @param request 前端提交的数据库连接配置
     * @return 探测结果封装；参数校验失败时携带 [DatabaseErrorCode.DATABASE_INVALID_CONFIG]
     */
    fun testConnection(request: DatabaseConfigRequest): Result<DatabaseTestResponse> {
        val validated = validateAndNormalize(request)
        if (validated.errorCode != CommonErrorCode.OK) {
            return Result.error(validated.errorCode, *validated.args)
        }
        val spec = checkNotNull(validated.data)
        val probe = databaseProbeService.probe(spec)

        val checkItems = probe.checks.map { item ->
            val localizedMessage = item.errorCode?.let { code ->
                i18nService.getMessage(code, item.detail ?: "")
            }
            DatabaseCheckItemResponse(
                stage = item.stage,
                status = item.status,
                errorCode = item.errorCode,
                message = localizedMessage,
                detail = item.detail
            )
        }

        val sqliteInspection = probe.sqlite?.let { details ->
            SqliteInspectionResponse(
                path = details.path,
                exists = details.exists,
                writable = details.writable,
                hasExistingData = details.hasExistingData
            )
        }

        val failureMessage = probe.failureCode?.let { code ->
            i18nService.getMessage(code, probe.failureDetail ?: "")
        }

        return Result.success(
            DatabaseTestResponse(
                success = probe.success,
                databaseVersion = probe.databaseVersion,
                pendingMigrations = probe.pendingMigrations,
                checks = checkItems,
                sqlite = sqliteInspection,
                failureCode = probe.failureCode,
                failureMessage = failureMessage,
                failureDetail = probe.failureDetail
            )
        )
    }

    /**
     * 校验数据库连接参数并执行探测，全部通过后加密保存为引导草稿（升级阶段缺失时直接持久化）。
     * 网络探测在 [BootstrapService] 锁外执行，避免阻塞引导状态快照读取；
     * 若提交密码与当前草稿占位密码匹配，则自动复用并重新加密保存。
     *
     * @param request 前端提交的数据库连接配置
     * @return 成功时返回最新引导状态快照；校验、探测失败或引导阶段冲突时返回对应错误码
     */
    fun saveDraft(request: DatabaseConfigRequest): Result<GetStatusResponse> {
        when (bootstrapService.snapshot().phase) {
            BootstrapPhase.INITIALIZED -> return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
            BootstrapPhase.CONFIRMING -> return Result.error(BootstrapErrorCode.BOOTSTRAP_CONFIRMING)
            BootstrapPhase.UPGRADING -> {
                if (databaseSetupStep.isConfigured()) {
                    return Result.error(BootstrapErrorCode.INSTANCE_ALREADY_INITIALIZED)
                }
            }

            BootstrapPhase.EDITING -> Unit
        }

        val validated = validateAndNormalize(request)
        if (validated.errorCode != CommonErrorCode.OK) {
            return Result.error(validated.errorCode, *validated.args)
        }
        val spec = checkNotNull(validated.data)

        val probe = databaseProbeService.probe(spec)
        if (!probe.success) {
            val failureCode = probe.failureCode ?: DatabaseErrorCode.DATABASE_CONNECTION_FAILED
            return Result.error(failureCode, probe.failureDetail ?: "")
        }

        return bootstrapService.saveDraft(databaseSetupStep) {
            val encryptedPassword = if (spec.type.supportsCredentials) {
                secretChannelManager
                    .getChannel(SecretChannelSpec.DATABASE)
                    .encryptText(spec.password)
            } else {
                ""
            }
            val placeholderPassword = if (spec.type.supportsCredentials) {
                generatePasswordPlaceholder()
            } else {
                ""
            }

            Result.success(
                DatabaseDraft(
                    type = spec.type,
                    host = spec.host,
                    port = spec.port,
                    database = spec.database,
                    schema = spec.schema,
                    username = spec.username,
                    encryptedPassword = encryptedPassword,
                    passwordPlaceholder = placeholderPassword,
                    sslMode = spec.sslMode,
                    createIfMissing = spec.createIfMissing
                )
            )
        }
    }

    /**
     * 校验并规范化数据库配置请求，按所选数据库类型的能力填充默认值并清理无关字段；
     * 若密码与当前草稿占位符一致则解密草稿密文还原真实密码。
     *
     * @param request 原始数据库配置请求
     * @return 校验通过时返回规范化的 [DatabaseConnectionSpec]，否则返回 [DatabaseErrorCode.DATABASE_INVALID_CONFIG]
     */
    private fun validateAndNormalize(request: DatabaseConfigRequest): Result<DatabaseConnectionSpec> {
        val host: String
        val port: Int?
        val sslMode: DatabaseSslMode?
        if (request.type.supportsNetwork) {
            host = (request.host ?: "").trim()
            if (!DatabaseSupport.isValidHost(host)) {
                return invalidConfig("host is blank or contains invalid characters")
            }

            port = request.port ?: request.type.defaultPort
            if (port == null || port !in 1..65535) {
                return invalidConfig("port must be between 1 and 65535")
            }

            sslMode = request.sslMode ?: DatabaseSslMode.PREFER
            if (sslMode !in request.type.supportedSslModes) {
                return invalidConfig("sslMode '$sslMode' is not supported for ${request.type.displayName}")
            }
        } else {
            host = ""
            port = null
            sslMode = null
        }

        val database = when (request.type) {
            DatabaseType.POSTGRESQL -> {
                val trimmed = (request.database ?: "").trim()
                if (!DatabaseSupport.isValidDatabaseName(trimmed)) {
                    return invalidConfig("database name is invalid")
                }
                trimmed
            }

            DatabaseType.SQLITE -> {
                val raw = (request.database ?: "").trim()
                if (raw.isNotEmpty() &&
                    raw != DatabaseSupport.SQLITE_RELATIVE_PATH &&
                    raw != DatabaseSupport.SQLITE_DATABASE_FILE_NAME
                ) {
                    return invalidConfig(
                        "SQLite does not support custom database paths and is fixed at ${DatabaseSupport.SQLITE_RELATIVE_PATH}"
                    )
                }
                val resolvedPath = DatabaseSupport.resolveSqliteDatabasePath(homeDirectoryInitializer.homeDir)
                if (Files.isDirectory(resolvedPath)) {
                    return invalidConfig("SQLite database path '$resolvedPath' points to a directory")
                }
                if (Files.exists(resolvedPath) && !Files.isRegularFile(resolvedPath)) {
                    return invalidConfig("SQLite database path '$resolvedPath' is not a regular file")
                }
                DatabaseSupport.SQLITE_RELATIVE_PATH
            }
        }

        val schema = if (request.type.supportsSchema) {
            val normalizedSchema = request.schema?.trim()?.takeIf { it.isNotEmpty() }
                ?: request.type.defaultSchema
                ?: "public"
            if (!DatabaseSupport.isValidSchemaName(normalizedSchema)) {
                return invalidConfig("schema name is invalid")
            }
            normalizedSchema
        } else {
            null
        }

        val username: String
        val plainPassword: String
        if (request.type.supportsCredentials) {
            username = (request.username ?: "").trim()
            if (username.isEmpty()) {
                return invalidConfig("username must not be blank")
            }

            val resolvedPassword = resolvePassword(request.password ?: "")
            if (resolvedPassword.errorCode != CommonErrorCode.OK) {
                return Result.error(resolvedPassword.errorCode, *resolvedPassword.args)
            }
            plainPassword = checkNotNull(resolvedPassword.data)
        } else {
            username = ""
            plainPassword = ""
        }

        if (request.createIfMissing && !request.type.supportsCreateIfMissing) {
            return invalidConfig("createIfMissing is not supported for ${request.type.displayName}")
        }

        return Result.success(
            DatabaseConnectionSpec(
                type = request.type,
                host = host,
                port = port,
                database = database,
                schema = schema,
                username = username,
                password = plainPassword,
                sslMode = sslMode,
                createIfMissing = request.createIfMissing
            )
        )
    }

    /**
     * 解析请求提交的密码：若与当前草稿中的占位密码一致则解密草稿密文，否则按用户新输入的明文处理。
     *
     * @param rawPassword 请求提交的密码字符串
     * @return 解析得到的明文密码结果
     */
    private fun resolvePassword(rawPassword: String): Result<String> {
        if (rawPassword.isEmpty()) {
            return invalidConfig("password must not be empty")
        }

        val draft = bootstrapService.getDraft(databaseSetupStep)
        if (draft != null &&
            draft.passwordPlaceholder.isNotEmpty() &&
            isPlaceholderPassword(rawPassword, draft.passwordPlaceholder)
        ) {
            return try {
                val plainPassword = secretChannelManager
                    .getChannel(SecretChannelSpec.DATABASE)
                    .decryptText(draft.encryptedPassword)
                Result.success(plainPassword)
            } catch (_: CryptoException) {
                invalidConfig("saved database credentials could not be decrypted; please re-enter password")
            }
        }

        return Result.success(rawPassword)
    }

    /**
     * 以常量时间比对请求密码是否等于当前草稿的占位密码。
     *
     * @param candidate 请求传入的密码
     * @param expected 草稿保存的占位密码
     * @return 匹配返回 true，否则返回 false
     */
    private fun isPlaceholderPassword(candidate: String, expected: String): Boolean =
        MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )

    /**
     * 生成高熵随机占位密码，避免暴露真实密码及长度，同时降低与用户输入碰撞的概率。
     *
     * @return 随机占位密码字符串
     */
    private fun generatePasswordPlaceholder(): String {
        val randomBytes = ByteArray(PASSWORD_PLACEHOLDER_BYTES)
        secureRandom.nextBytes(randomBytes)
        return PASSWORD_PLACEHOLDER_PREFIX + EncodingSupport.encodeBase64Url(randomBytes)
    }

    /**
     * 构造配置参数校验失败结果。
     *
     * @param reason 具体字段错误原因
     * @return 携带 [DatabaseErrorCode.DATABASE_INVALID_CONFIG] 的错误结果
     */
    private fun <T> invalidConfig(reason: String): Result<T> =
        Result.error(DatabaseErrorCode.DATABASE_INVALID_CONFIG, reason)
}
