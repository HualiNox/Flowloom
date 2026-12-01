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
 * MyBatis / PostgreSQL 的 [UUID] 类型处理器，统一处理 `uuid` 列与 [UUID] 对象之间的双向映射。
 */
@MappedTypes(UUID::class)
class UuidTypeHandler : BaseTypeHandler<UUID>() {
    override fun setNonNullParameter(ps: PreparedStatement, i: Int, parameter: UUID, jdbcType: JdbcType?) {
        ps.setObject(i, parameter, Types.OTHER)
    }

    override fun getNullableResult(rs: ResultSet, columnName: String): UUID? =
        toUuid(rs.getObject(columnName))

    override fun getNullableResult(rs: ResultSet, columnIndex: Int): UUID? =
        toUuid(rs.getObject(columnIndex))

    override fun getNullableResult(cs: CallableStatement, columnIndex: Int): UUID? =
        toUuid(cs.getObject(columnIndex))

    private fun toUuid(value: Any?): UUID? =
        when (value) {
            null -> null
            is UUID -> value
            is String -> UUID.fromString(value)
            else -> UUID.fromString(value.toString())
        }
}
