package com.mewrix.flowloom.core.database

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * 数据库配置与检验相关的业务错误码及国际化消息键。
 *
 * @property messageKey 国际化资源文件中的消息键
 */
enum class DatabaseErrorCode(
    private val messageKey: String
) : ErrorCode {
    /** 数据库连接参数校验失败（如主机、端口、库名、Schema 或 SSL 模式非法） */
    DATABASE_INVALID_CONFIG("database.invalid_config");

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
