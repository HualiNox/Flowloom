package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.bootstrap.instance.InstanceErrorCode

/**
 * 实例 URL 后端可达性探测接口响应。
 *
 * @property reachable 该 URL 是否成功连通并命中当前 Flowloom 后端实例
 * @property normalizedUrl 规范化后的实例基础 URL
 * @property latencyMs 本次探测往返耗时（毫秒）
 * @property errorCode 探测失败时的业务错误码；成功时省略
 * @property message 探测失败时的国际化错误提示；成功时省略
 * @property detail 探测失败时的底层诊断详情；成功时省略
 */
data class InstanceTestResponse(
    val reachable: Boolean,
    val normalizedUrl: String,
    val latencyMs: Long,

    @JsonInclude(JsonInclude.Include.NON_NULL)
    val errorCode: InstanceErrorCode? = null,

    @JsonInclude(JsonInclude.Include.NON_NULL)
    val message: String? = null,

    @JsonInclude(JsonInclude.Include.NON_NULL)
    val detail: String? = null
)
