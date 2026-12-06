package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.database.DatabaseSslMode
import com.mewrix.flowloom.core.database.DatabaseType

/**
 * 引导阶段查询支持的数据库列表响应。
 *
 * @property databases 当前系统支持的数据库类型及其默认配置元数据列表
 */
data class SupportedDatabasesResponse(
    val databases: List<SupportedDatabaseDescriptor>
)

/**
 * 单个受支持数据库类型的元数据描述，供前端渲染表单与默认值。
 *
 * @property type 数据库类型枚举值
 * @property displayName 展示名称
 * @property defaultPort 默认端口号；嵌入式数据库不使用端口时为 null
 * @property defaultSchema 默认 Schema 名称；不支持 Schema 时为 null
 * @property supportsNetwork 是否需要配置网络主机与端口
 * @property supportsCredentials 是否需要配置数据库用户名与密码
 * @property supportsSchema 是否支持配置 Schema
 * @property supportsCustomDatabase 是否支持由用户自定义目标数据库名称或文件路径
 * @property supportsCreateIfMissing 是否提供目标数据库不存在时自动创建选项
 * @property fixedDatabasePath 固定数据库文件路径（如 SQLite 的 `{homeDir}/database/flowloom.db`）；支持自定义时省略
 * @property minimumMajorVersion 要求的最低主版本号
 * @property sslModes 支持的 SSL/TLS 连接模式列表
 */
data class SupportedDatabaseDescriptor(
    val type: DatabaseType,
    val displayName: String,
    val defaultPort: Int?,
    val defaultSchema: String?,
    val supportsNetwork: Boolean,
    val supportsCredentials: Boolean,
    val supportsSchema: Boolean,
    val supportsCustomDatabase: Boolean,
    val supportsCreateIfMissing: Boolean,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val fixedDatabasePath: String? = null,
    val minimumMajorVersion: Int,
    val sslModes: List<DatabaseSslMode>
)
