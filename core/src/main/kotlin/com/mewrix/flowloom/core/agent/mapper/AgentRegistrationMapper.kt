package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.AgentRegistration
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Select
import java.time.Instant

/**
 * 仅用于查询 token 状态所需的最小字段投影。
 *
 * @property used 是否已使用
 * @property expiredAt 过期时间
 */
data class AgentRegistrationStatusProjection(
    var used: Boolean = false,
    var expiredAt: Instant? = null
)

/**
 * `agent_registration` 表的 MyBatis Mapper。
 */
@Mapper
interface AgentRegistrationMapper {
    /**
     * 插入一条临时注册 token 哈希记录。
     *
     * @param registration 注册记录实体
     * @return 受影响的行数
     */
    @Insert(
        """
        INSERT INTO agent_registration (token_hash, used, created_at, expired_at)
        VALUES (#{tokenHash}, #{used}, #{createdAt}, #{expiredAt})
        """
    )
    fun insert(registration: AgentRegistration): Int

    /**
     * 按 token 的 SHA-256 哈希查询注册状态所需的最小字段。
     *
     * @param tokenHash 临时注册 token 的 SHA-256 哈希值
     * @return 匹配记录的状态投影；不存在时返回 null
     */
    @Select(
        """
        SELECT used, expired_at AS expiredAt
        FROM agent_registration
        WHERE token_hash = #{tokenHash}
        """
    )
    fun findStatusByTokenHash(tokenHash: String): AgentRegistrationStatusProjection?
}
