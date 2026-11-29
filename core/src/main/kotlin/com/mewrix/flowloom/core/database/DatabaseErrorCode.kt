package com.mewrix.flowloom.core.database

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * 数据库配置、连接探测与迁移预检相关的业务错误码及国际化消息键。
 *
 * @property messageKey 国际化资源文件中的消息键
 */
enum class DatabaseErrorCode(
    private val messageKey: String
) : ErrorCode {
    /** 数据库连接参数校验失败（如主机、端口、库名、Schema 或 SSL 模式非法） */
    DATABASE_INVALID_CONFIG("database.invalid_config"),

    /** 无法连接到目标数据库服务器或网络/TLS 握手失败 */
    DATABASE_CONNECTION_FAILED("database.connection_failed"),

    /** 数据库用户名或密码认证失败 */
    DATABASE_AUTH_FAILED("database.auth_failed"),

    /** 指定的目标数据库不存在 */
    DATABASE_NOT_FOUND("database.not_found"),

    /** 数据库主版本低于最低要求 */
    DATABASE_VERSION_UNSUPPORTED("database.version_unsupported"),

    /** 目标数据库处于只读状态（如连接到了只读从库），无法执行迁移与写入 */
    DATABASE_READ_ONLY("database.read_only"),

    /** 当前数据库账号缺少创建 Schema、建表或读写迁移所需权限 */
    DATABASE_PERMISSION_DENIED("database.permission_denied"),

    /** 目标数据库/Schema 非空或已包含现有对象/数据，不允许写入以避免污染 */
    DATABASE_SCHEMA_NOT_EMPTY("database.schema_not_empty"),

    /** Flyway 迁移脚本校验失败（如校验和冲突、脚本缺失或命名非法） */
    DATABASE_MIGRATION_VALIDATION_FAILED("database.migration_validation_failed"),

    /** 数据库中存在失败状态的历史迁移记录，无法直接迁移 */
    DATABASE_MIGRATION_HISTORY_FAILED("database.migration_history_failed");

    /**
     * 获取业务错误码名称。
     *
     * @return 错误码枚举名
     */
    override fun getCode(): String = this.name

    /**
     * 获取对应的国际化消息键。
     *
     * @return 消息键字符串
     */
    override fun getMessageKey(): String = this.messageKey
}
