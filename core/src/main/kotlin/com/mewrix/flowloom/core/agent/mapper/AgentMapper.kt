package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.Agent
import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select

/**
 * `agent` 表的 MyBatis Mapper。
 */
@Mapper
interface AgentMapper {
    /**
     * 持久化已通过握手校验的 Agent 记录；若该身份公钥已注册则幂等忽略。
     *
     * @param agent Agent 实体
     * @return 受影响的行数
     */
    @Insert(
        """
        INSERT INTO agent (id, created_at)
        VALUES (#{id}, #{createdAt})
        ON CONFLICT (id) DO NOTHING
        """
    )
    fun insertIfAbsent(agent: Agent): Int

    /**
     * 查询所有已注册的 Agent 记录，按注册时间倒序排列。
     *
     * @return 已注册 Agent 列表
     */
    @Select(
        """
        SELECT id, created_at AS createdAt
        FROM agent
        ORDER BY created_at DESC, id ASC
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
        SELECT id, created_at AS createdAt
        FROM agent
        WHERE id = #{id}
        """
    )
    fun findById(@Param("id") id: String): Agent?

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
