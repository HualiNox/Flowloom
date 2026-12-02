package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.AgentRegistration
import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update
import java.time.Instant

/**
 * 仅用于查询 token 状态所需的最小字段投影。
 *
 * @property used 是否已使用
 * @property agentId 完成注册后关联的设备 ID
 * @property expiredAt 过期时间
 */
data class AgentRegistrationStatusProjection(
    var used: Boolean = false,
    var agentId: String? = null,
    var expiredAt: Instant? = null
)

/**
 * 待确认注册挑战的最小字段投影。
 *
 * @property tokenHash 关联注册记录的 token SHA-256 哈希
 * @property challenge 握手阶段下发的明文随机挑战串
 * @property expiredAt 过期时间
 */
data class AgentRegistrationChallengeProjection(
    var tokenHash: String = "",
    var challenge: String? = null,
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
        SELECT used,
               agent_id AS agentId,
               expired_at AS expiredAt
        FROM agent_registration
        WHERE token_hash = #{tokenHash}
        """
    )
    fun findStatusByTokenHash(tokenHash: String): AgentRegistrationStatusProjection?

    /**
     * 按 Agent Ed25519 公钥查询尚未核销的待确认挑战记录。
     *
     * @param agentId 规范化后的 32 字节 Ed25519 公钥（Base64URL）
     * @return 匹配的挑战投影；不存在时返回 null
     */
    @Select(
        """
        SELECT token_hash AS tokenHash,
               challenge,
               expired_at AS expiredAt
        FROM agent_registration
        WHERE agent_id = #{agentId}
          AND NOT used
        ORDER BY created_at DESC
        LIMIT 1
        """
    )
    fun findPendingChallengeByAgentId(@Param("agentId") agentId: String): AgentRegistrationChallengeProjection?

    /**
     * 将本次握手生成的 `agent_id` 与 `challenge` 绑定到尚未使用且未过期的临时注册 token 记录。
     *
     * @param tokenHash 临时注册 token 的 SHA-256 哈希值
     * @param agentId 规范化后的 Agent Ed25519 公钥
     * @param challenge 服务端生成的明文随机挑战串
     * @param now 当前时间，用于校验尚未过期
     * @return 更新行数；返回 1 表示绑定成功，返回 0 表示已被使用、已过期或不存在
     */
    @Update(
        """
        UPDATE agent_registration
        SET agent_id = #{agentId},
            challenge = #{challenge}
        WHERE token_hash = #{tokenHash}
          AND NOT used
          AND expired_at > #{now}
        """
    )
    fun bindChallenge(
        @Param("tokenHash") tokenHash: String,
        @Param("agentId") agentId: String,
        @Param("challenge") challenge: String,
        @Param("now") now: Instant
    ): Int

    /**
     * 清空同一 `agent_id` 在其他未核销注册记录上遗留的旧挑战绑定，保证每个设备仅保留最新一次握手挑战。
     *
     * @param agentId 规范化后的 Agent Ed25519 公钥
     * @param exceptTokenHash 本次保留的新记录 token 哈希
     * @return 清理行数
     */
    @Update(
        """
        UPDATE agent_registration
        SET agent_id = NULL,
            challenge = NULL
        WHERE agent_id = #{agentId}
          AND NOT used
          AND token_hash <> #{exceptTokenHash}
        """
    )
    fun clearPendingByAgentId(
        @Param("agentId") agentId: String,
        @Param("exceptTokenHash") exceptTokenHash: String
    ): Int

    /**
     * 清空指定 `agent_id` 在所有未核销注册记录上遗留的待确认挑战绑定（用于删除设备时顺带清理握手状态）。
     *
     * @param agentId 规范化后的 Agent Ed25519 公钥
     * @return 清理行数
     */
    @Update(
        """
        UPDATE agent_registration
        SET agent_id = NULL,
            challenge = NULL
        WHERE agent_id = #{agentId}
          AND NOT used
        """
    )
    fun clearAllPendingByAgentId(@Param("agentId") agentId: String): Int

    /**
     * 原子核销尚未使用且未过期的临时注册 token，清空 `challenge` 临时字段并保留关联的 `agent_id` 供前端状态轮询消费。
     *
     * @param tokenHash 临时注册 token 的 SHA-256 哈希值
     * @param agentId 规范化后的 Agent Ed25519 公钥
     * @param challenge 待核销的明文挑战串
     * @param usedAt 核销时间戳（同时用于校验尚未过期）
     * @return 更新行数；返回 1 表示核销成功，返回 0 表示已被并发消费、已被覆盖、已过期或不存在
     */
    @Update(
        """
        UPDATE agent_registration
        SET used = TRUE,
            used_at = #{usedAt},
            challenge = NULL
        WHERE token_hash = #{tokenHash}
          AND agent_id = #{agentId}
          AND challenge = #{challenge}
          AND NOT used
          AND expired_at > #{usedAt}
        """
    )
    fun markAsUsedAndClearChallenge(
        @Param("tokenHash") tokenHash: String,
        @Param("agentId") agentId: String,
        @Param("challenge") challenge: String,
        @Param("usedAt") usedAt: Instant
    ): Int

    /**
     * 原子删除已被使用的临时注册记录，确保已使用状态被前端消费后移除当前记录。
     *
     * @param tokenHash 临时注册 token 的 SHA-256 哈希值
     * @return 删除行数；返回 1 表示移除成功，返回 0 表示已被其他请求消费或不存在
     */
    @Delete(
        """
        DELETE FROM agent_registration
        WHERE token_hash = #{tokenHash}
          AND used
        """
    )
    fun deleteUsedByTokenHash(@Param("tokenHash") tokenHash: String): Int
}
