package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude

data class ConfirmBootstrapResponse(
    /** 任一步骤要求重启才能生效时为 true，前端应提示用户重启服务 */
    val restartRequired: Boolean = false,

    /**
     * 确认失败时，写入失败的步骤 ID。
     * 除各步骤自己的 ID 外，写入实例信息失败时为 "instance"，写入管理员账号失败时为 "admin"。
     * 确认成功时省略。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failedStep: String? = null
)
