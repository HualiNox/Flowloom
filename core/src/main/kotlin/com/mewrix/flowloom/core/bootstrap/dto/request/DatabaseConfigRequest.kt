package com.mewrix.flowloom.core.bootstrap.dto.request

import com.mewrix.flowloom.core.database.DatabaseSslMode
import com.mewrix.flowloom.core.database.DatabaseType

/**
 * 引导阶段提交的数据库连接配置请求。
 * 重写 [toString] 以避免密码意外输出到日志中。
 *
 * @property type 数据库类型
 * @property host 数据库主机名或 IP 地址；嵌入式数据库（如 SQLite）可省略或为 null
 * @property port 数据库端口号；为 null 时使用所选数据库类型的默认端口
 * @property database 目标数据库名称；固定路径 SQLite 无需提供且不接受自定义路径
 * @property schema 目标 Schema 名称；为空或 null 时使用所选数据库类型的默认 Schema
 * @property username 数据库登录用户名；无需认证的嵌入式数据库可省略或为 null
 * @property password 数据库登录明文密码；无需认证的嵌入式数据库可省略或为 null
 * @property sslMode SSL/TLS 连接模式；支持网络 SSL 时为 null 默认使用 [DatabaseSslMode.PREFER]
 * @property createIfMissing 目标数据库不存在时是否允许自动创建（默认 false；仅支持自定义建库的数据库可用）
 */
class DatabaseConfigRequest(
    val type: DatabaseType,
    val host: String? = null,
    val port: Int? = null,
    val database: String? = null,
    val schema: String? = null,
    val username: String? = null,
    val password: String? = null,
    val sslMode: DatabaseSslMode? = null,
    val createIfMissing: Boolean = false
) {
    /**
     * 返回脱敏后的请求描述，隐藏明文密码。
     *
     * @return 脱敏后的字符串表示
     */
    override fun toString(): String =
        "DatabaseConfigRequest(type=$type, host=$host, port=$port, database=$database, " +
                "schema=$schema, username=$username, password=***, sslMode=$sslMode, createIfMissing=$createIfMissing)"
}
