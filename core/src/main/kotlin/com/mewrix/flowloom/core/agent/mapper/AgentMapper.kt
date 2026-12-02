package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.Agent
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper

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
}
