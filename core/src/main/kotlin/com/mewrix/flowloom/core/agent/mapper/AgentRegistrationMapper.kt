package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.AgentRegistration
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper

/**
 * `agent_registration` 表的 MyBatis Mapper。
 */
@Mapper
interface AgentRegistrationMapper {
    /**
     * 插入一条临时注册 token 记录。
     *
     * @param registration 注册记录实体
     * @return 受影响的行数
     */
    @Insert(
        """
        INSERT INTO agent_registration (token, used, created_at, expired_at)
        VALUES (#{token}, #{used}, #{createdAt}, #{expiredAt})
        """
    )
    fun insert(registration: AgentRegistration): Int
}
