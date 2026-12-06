package com.mewrix.flowloom.core.database

import org.apache.ibatis.type.BaseTypeHandler
import org.apache.ibatis.type.JdbcType
import org.apache.ibatis.type.MappedTypes
import java.sql.CallableStatement
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID

/**
 * MyBatis 多方言（PostgreSQL / SQLite）的 [UUID] 类型处理器，
 * 在 PostgreSQL 上绑定 `Types.OTHER` 原生 `uuid` 列，在 SQLite 上以标准 UUID 字符串绑定与读取。
 */
@MappedTypes(UUID::class)
class UuidTypeHandler : BaseTypeHandler<UUID>() {
    override fun setNonNullParameter(ps: PreparedStatement, i: Int, parameter: UUID, jdbcType: JdbcType?) {
        if (isSqlite(ps)) {
            ps.setString(i, parameter.toString())
        } else {
            ps.setObject(i, parameter, Types.OTHER)
        }
    }

    override fun getNullableResult(rs: ResultSet, columnName: String): UUID? =
        toUuid(rs.getObject(columnName))

    override fun getNullableResult(rs: ResultSet, columnIndex: Int): UUID? =
        toUuid(rs.getObject(columnIndex))

    override fun getNullableResult(cs: CallableStatement, columnIndex: Int): UUID? =
        toUuid(cs.getObject(columnIndex))

    private fun isSqlite(ps: PreparedStatement): Boolean =
        runCatching {
            ps.connection.metaData.databaseProductName.equals("SQLite", ignoreCase = true)
        }.getOrDefault(false)

    private fun toUuid(value: Any?): UUID? =
        when (value) {
            null -> null
            is UUID -> value
            is String -> UUID.fromString(value)
            else -> UUID.fromString(value.toString())
        }
}
