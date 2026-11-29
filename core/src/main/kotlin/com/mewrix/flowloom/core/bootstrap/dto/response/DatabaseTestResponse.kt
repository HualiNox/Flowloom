package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.database.DatabaseCheckStage
import com.mewrix.flowloom.core.database.DatabaseCheckStatus
import com.mewrix.flowloom.core.database.DatabaseErrorCode

/**
 * 引导阶段数据库连接测试接口的响应结果，展示连通性、权限与空库/迁移预检的分阶段结果。
 *
 * @property success 所有阶段是否全部校验通过
 * @property databaseVersion 目标数据库版本文本；未连通时省略
 * @property pendingMigrations 待执行的 Flyway 迁移脚本数量
 * @property checks 按执行顺序排列的分阶段检查明细
 * @property failureCode 首个失败阶段对应的业务错误码；全部通过时省略
 * @property failureMessage 首个失败阶段对应的本地化提示消息；全部通过时省略
 * @property failureDetail 首个失败阶段的底层诊断详情；全部通过时省略
 */
data class DatabaseTestResponse(
    val success: Boolean,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val databaseVersion: String? = null,
    val pendingMigrations: Int,
    val checks: List<DatabaseCheckItemResponse>,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failureCode: DatabaseErrorCode? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failureMessage: String? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failureDetail: String? = null
)

/**
 * 单个检查阶段的响应明细。
 *
 * @property stage 检查阶段标识
 * @property status 检查状态（PASSED / FAILED / SKIPPED）
 * @property errorCode 失败时的业务错误码；通过或跳过时省略
 * @property message 失败时的本地化错误提示；通过或跳过时省略
 * @property detail 附加说明或底层诊断信息；无内容时省略
 */
data class DatabaseCheckItemResponse(
    val stage: DatabaseCheckStage,
    val status: DatabaseCheckStatus,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val errorCode: DatabaseErrorCode? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val message: String? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val detail: String? = null
)
