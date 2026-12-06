package com.mewrix.flowloom.core.execution.variable

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update

/**
 * `workflow_variable` 表 MyBatis Mapper（兼容 SQLite 与 PostgreSQL）。
 */
@Mapper
interface WorkflowVariableMapper {

    @Insert(
        """
        INSERT INTO workflow_variable (id, scope_type, scope_id, name, value, description, created_at, updated_at)
        VALUES (#{id}, #{scopeType}, #{scopeId}, #{name}, #{value}, #{description}, #{createdAt}, #{updatedAt})
        ON CONFLICT (scope_type, scope_id, name) DO UPDATE SET
            value = EXCLUDED.value,
            description = EXCLUDED.description,
            updated_at = EXCLUDED.updated_at
        """
    )
    fun upsertByScopeAndName(entity: WorkflowVariableEntity): Int

    @Update(
        """
        UPDATE workflow_variable
        SET name = #{name},
            value = #{value},
            description = #{description},
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """
    )
    fun updateById(entity: WorkflowVariableEntity): Int

    @Select(
        """
        SELECT id,
               scope_type AS scopeType,
               scope_id AS scopeId,
               name,
               value,
               description,
               created_at AS createdAt,
               updated_at AS updatedAt
        FROM workflow_variable
        WHERE id = #{id}
        """
    )
    fun findById(@Param("id") id: String): WorkflowVariableEntity?

    @Select(
        """
        SELECT id,
               scope_type AS scopeType,
               scope_id AS scopeId,
               name,
               value,
               description,
               created_at AS createdAt,
               updated_at AS updatedAt
        FROM workflow_variable
        WHERE scope_type = #{scopeType}
          AND scope_id = #{scopeId}
        ORDER BY name ASC
        """
    )
    fun findByScope(
        @Param("scopeType") scopeType: String,
        @Param("scopeId") scopeId: String
    ): List<WorkflowVariableEntity>

    @Select(
        """
        SELECT id,
               scope_type AS scopeType,
               scope_id AS scopeId,
               name,
               value,
               description,
               created_at AS createdAt,
               updated_at AS updatedAt
        FROM workflow_variable
        WHERE scope_type = #{scopeType}
          AND scope_id = #{scopeId}
          AND name = #{name}
        """
    )
    fun findByScopeAndName(
        @Param("scopeType") scopeType: String,
        @Param("scopeId") scopeId: String,
        @Param("name") name: String
    ): WorkflowVariableEntity?

    @Delete(
        """
        DELETE FROM workflow_variable
        WHERE id = #{id}
        """
    )
    fun deleteById(@Param("id") id: String): Int

    @Delete(
        """
        DELETE FROM workflow_variable
        WHERE scope_type = 'WORKFLOW'
          AND scope_id = #{workflowId}
        """
    )
    fun deleteByWorkflowId(@Param("workflowId") workflowId: String): Int
}
