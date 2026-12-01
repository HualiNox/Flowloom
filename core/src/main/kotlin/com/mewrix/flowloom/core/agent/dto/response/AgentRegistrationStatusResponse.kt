package com.mewrix.flowloom.core.agent.dto.response

/**
 * 临时注册 token 的状态枚举。
 */
enum class AgentRegistrationStatus {
    /** token 有效且尚未被使用，等待 Agent 完成注册 */
    PENDING,

    /** token 已被使用 */
    USED,

    /** token 已超过有效期 */
    EXPIRED
}

/**
 * 查询 Agent 注册 token 状态的响应数据。
 *
 * @property status 当前 token 状态
 */
data class AgentRegistrationStatusResponse(
    val status: AgentRegistrationStatus
)
