package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.Agent
import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update
import java.time.Instant

/**
 * `agent` 表的 MyBatis Mapper。
 */
@Mapper
interface AgentMapper {
    /**
     * 持久化已通过握手校验的 Agent 记录；若该身份公钥已注册，则使用最新上报的设备字段与指纹覆盖更新，
     * 同时保留首次注册时间与已有的默认执行设备标记（`is_default`）。
     *
     * @param agent Agent 实体
     * @return 受影响的行数
     */
    @Insert(
        """
        INSERT INTO agent (id, hostname, tag, agent_version, os, arch, fingerprint, created_at, updated_at)
        VALUES (#{id}, #{hostname}, #{tag}, #{agentVersion}, #{os}, #{arch}, #{fingerprint}, #{createdAt}, #{updatedAt})
        ON CONFLICT (id) DO UPDATE SET
            hostname = EXCLUDED.hostname,
            tag = EXCLUDED.tag,
            agent_version = EXCLUDED.agent_version,
            os = EXCLUDED.os,
            arch = EXCLUDED.arch,
            fingerprint = EXCLUDED.fingerprint,
            updated_at = EXCLUDED.updated_at
        """
    )
    fun upsert(agent: Agent): Int

    /**
     * 查询所有已注册的 Agent 记录，按默认执行设备优先、注册时间倒序排列。
     *
     * @return 已注册 Agent 列表
     */
    @Select(
        """
        SELECT id,
               hostname,
               tag,
               agent_version AS agentVersion,
               os,
               arch,
               fingerprint,
               is_default AS defaultAgent,
               created_at AS createdAt,
               updated_at AS updatedAt,
               last_heartbeat_at AS lastHeartbeatAt
        FROM agent
        ORDER BY is_default DESC, created_at DESC, id ASC
        """
    )
    fun findAll(): List<Agent>

    /**
     * 按唯一标识查询单个已注册 Agent 记录。
     *
     * @param id Agent 唯一标识
     * @return 匹配的 Agent 实体；不存在时返回 null
     */
    @Select(
        """
        SELECT id,
               hostname,
               tag,
               agent_version AS agentVersion,
               os,
               arch,
               fingerprint,
               is_default AS defaultAgent,
               created_at AS createdAt,
               updated_at AS updatedAt,
               last_heartbeat_at AS lastHeartbeatAt
        FROM agent
        WHERE id = #{id}
        """
    )
    fun findById(@Param("id") id: String): Agent?

    /**
     * 查询当前配置的默认执行 Agent 记录。
     *
     * @return 默认执行 Agent 实体；尚未配置时返回 null
     */
    @Select(
        """
        SELECT id,
               hostname,
               tag,
               agent_version AS agentVersion,
               os,
               arch,
               fingerprint,
               is_default AS defaultAgent,
               created_at AS createdAt,
               updated_at AS updatedAt,
               last_heartbeat_at AS lastHeartbeatAt
        FROM agent
        WHERE is_default
        LIMIT 1
        """
    )
    fun findDefault(): Agent?

    /**
     * 统计当前已注册的 Agent 总数。
     *
     * @return 已注册设备数量
     */
    @Select(
        """
        SELECT COUNT(*)
        FROM agent
        """
    )
    fun countAll(): Long

    /**
     * 判断指定 `agentId` 是否为已注册设备。
     *
     * @param id Agent 唯一标识
     * @return 存在返回 true，否则返回 false
     */
    @Select(
        """
        SELECT EXISTS(
            SELECT 1
            FROM agent
            WHERE id = #{id}
        )
        """
    )
    fun existsById(@Param("id") id: String): Boolean

    /**
     * 清除当前默认执行 Agent 标记。
     *
     * @return 受影响的行数
     */
    @Update(
        """
        UPDATE agent
        SET is_default = FALSE
        WHERE is_default
        """
    )
    fun clearDefault(): Int

    /**
     * 将指定已注册 Agent 标记为默认执行设备（调用前需确保先清理原有默认标记以满足唯一约束）。
     *
     * @param id Agent 唯一标识
     * @return 更新行数；返回 1 表示更新成功，返回 0 表示设备不存在
     */
    @Update(
        """
        UPDATE agent
        SET is_default = TRUE
        WHERE id = #{id}
        """
    )
    fun markAsDefault(@Param("id") id: String): Int

    /**
     * 更新指定已注册 Agent 的最近一次心跳时间。
     *
     * @param id Agent 唯一标识
     * @param lastHeartbeatAt 本次心跳时间
     * @return 更新行数；返回 1 表示更新成功，返回 0 表示设备不存在
     */
    @Update(
        """
        UPDATE agent
        SET last_heartbeat_at = #{lastHeartbeatAt}
        WHERE id = #{id}
        """
    )
    fun updateLastHeartbeatAt(
        @Param("id") id: String,
        @Param("lastHeartbeatAt") lastHeartbeatAt: Instant
    ): Int

    /**
     * 更新指定已注册 Agent 的设备元数据、组合指纹及最近心跳/更新时间。
     *
     * @param agent 包含最新设备字段与时间戳的 Agent 实体
     * @return 更新行数；返回 1 表示更新成功，返回 0 表示设备不存在
     */
    @Update(
        """
        UPDATE agent
        SET hostname = #{hostname},
            tag = #{tag},
            agent_version = #{agentVersion},
            os = #{os},
            arch = #{arch},
            fingerprint = #{fingerprint},
            updated_at = #{updatedAt},
            last_heartbeat_at = #{lastHeartbeatAt}
        WHERE id = #{id}
        """
    )
    fun updateMetadata(agent: Agent): Int

    /**
     * 按唯一标识删除已注册 Agent 记录。
     *
     * @param id Agent 唯一标识
     * @return 删除行数；返回 1 表示删除成功，返回 0 表示目标不存在
     */
    @Delete(
        """
        DELETE FROM agent
        WHERE id = #{id}
        """
    )
    fun deleteById(@Param("id") id: String): Int
}
