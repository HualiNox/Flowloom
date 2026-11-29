package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import java.util.UUID

/**
 * 实例后端连通性探针端点（`/api/v1/instance/ping`）响应。
 *
 * @property instanceId 当前运行的 Flowloom Core 实例唯一标识
 * @property challenge 回显的随机挑战令牌，用于防止代理缓存或误判
 */
data class InstancePingResponse(
    val instanceId: UUID,

    @JsonInclude(JsonInclude.Include.NON_NULL)
    val challenge: String? = null
)
