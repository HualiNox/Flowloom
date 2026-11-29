package com.mewrix.flowloom.core.bootstrap.database

import com.mewrix.flowloom.core.bootstrap.BootstrapService
import com.mewrix.flowloom.core.bootstrap.dto.request.DatabaseConfigRequest
import com.mewrix.flowloom.core.bootstrap.dto.response.GetStatusResponse
import com.mewrix.flowloom.core.bootstrap.dto.response.SupportedDatabaseDescriptor
import com.mewrix.flowloom.core.bootstrap.dto.response.SupportedDatabasesResponse
import com.mewrix.flowloom.core.common.Result
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.crypto.SecretChannelManager
import com.mewrix.flowloom.core.crypto.SecretChannelSpec
import com.mewrix.flowloom.core.database.DatabaseConnectionSpec
import com.mewrix.flowloom.core.database.DatabaseErrorCode
import com.mewrix.flowloom.core.database.DatabaseSslMode
import com.mewrix.flowloom.core.database.DatabaseSupport
import com.mewrix.flowloom.core.database.DatabaseType
import org.springframework.stereotype.Service

/**
 * 数据库引导业务服务，负责提供受支持的数据库目录并校验、加密保存数据库配置草稿。
 *
 * @param bootstrapService 引导流程管理服务
 * @param databaseSetupStep 数据库引导步骤定义
 * @param secretChannelManager 信封加密通道管理器，用于在保存草稿时立即加密密码
 */
@Service
class DatabaseBootstrapService(
    private val bootstrapService: BootstrapService,
    private val databaseSetupStep: DatabaseSetupStep,
    private val secretChannelManager: SecretChannelManager
) {
    /**
     * 获取当前系统支持的数据库类型列表及其默认元数据。
     *
     * @return [SupportedDatabasesResponse]
     */
    fun supportedDatabases(): SupportedDatabasesResponse =
        SupportedDatabasesResponse(
            databases = DatabaseType.entries.map { type ->
                SupportedDatabaseDescriptor(
                    type = type,
                    displayName = type.displayName,
                    defaultPort = type.defaultPort,
                    defaultSchema = type.defaultSchema,
                    supportsSchema = type.supportsSchema,
                    minimumMajorVersion = type.minimumMajorVersion,
                    sslModes = type.supportedSslModes
                )
            }
        )

    /**
     * 校验数据库配置请求并保存为引导草稿（密码经信封加密后暂存内存，不落盘）。
     *
     * @param request 前端提交的数据库连接配置
     * @return 成功时返回最新引导状态快照；参数非法或引导阶段不允许修改时返回对应错误码
     */
    fun saveDraft(request: DatabaseConfigRequest): Result<GetStatusResponse> =
        bootstrapService.saveDraft(databaseSetupStep) {
            val validated = validateAndNormalize(request)
            if (validated.errorCode != CommonErrorCode.OK) {
                return@saveDraft Result.error(validated.errorCode, *validated.args)
            }
            val spec = checkNotNull(validated.data)
            val encryptedPassword = secretChannelManager
                .getChannel(SecretChannelSpec.DATABASE)
                .encryptText(spec.password)

            Result.success(
                DatabaseDraft(
                    type = spec.type,
                    host = spec.host,
                    port = spec.port,
                    database = spec.database,
                    schema = spec.schema,
                    username = spec.username,
                    encryptedPassword = encryptedPassword,
                    sslMode = spec.sslMode
                )
            )
        }

    /**
     * 校验并规范化数据库配置请求，为未填写的端口、Schema 和 SSL 模式填充默认值。
     *
     * @param request 原始数据库配置请求
     * @return 校验通过时返回规范化的 [DatabaseConnectionSpec]，否则返回 [DatabaseErrorCode.DATABASE_INVALID_CONFIG]
     */
    private fun validateAndNormalize(request: DatabaseConfigRequest): Result<DatabaseConnectionSpec> {
        val host = request.host.trim()
        if (!DatabaseSupport.isValidHost(host)) {
            return invalidConfig("host is blank or contains invalid characters")
        }

        val port = request.port ?: request.type.defaultPort
        if (port !in 1..65535) {
            return invalidConfig("port must be between 1 and 65535")
        }

        val database = request.database.trim()
        if (!DatabaseSupport.isValidDatabaseName(database)) {
            return invalidConfig("database name is invalid")
        }

        val schema = request.schema?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.type.defaultSchema
            ?: "public"
        if (request.type.supportsSchema && !DatabaseSupport.isValidSchemaName(schema)) {
            return invalidConfig("schema name is invalid")
        }

        val username = request.username.trim()
        if (username.isEmpty()) {
            return invalidConfig("username must not be blank")
        }

        if (request.password.isEmpty()) {
            return invalidConfig("password must not be empty")
        }

        val sslMode = request.sslMode ?: DatabaseSslMode.PREFER
        if (sslMode !in request.type.supportedSslModes) {
            return invalidConfig("sslMode '$sslMode' is not supported for ${request.type.displayName}")
        }

        return Result.success(
            DatabaseConnectionSpec(
                type = request.type,
                host = host,
                port = port,
                database = database,
                schema = schema,
                username = username,
                password = request.password,
                sslMode = sslMode
            )
        )
    }

    /**
     * 构造配置参数校验失败结果。
     *
     * @param reason 具体字段错误原因
     * @return 携带 [DatabaseErrorCode.DATABASE_INVALID_CONFIG] 的错误结果
     */
    private fun invalidConfig(reason: String): Result<DatabaseConnectionSpec> =
        Result.error(DatabaseErrorCode.DATABASE_INVALID_CONFIG, reason)
}
