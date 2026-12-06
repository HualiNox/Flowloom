package com.mewrix.flowloom.core.bootstrap.dto.response

import com.fasterxml.jackson.annotation.JsonInclude
import com.mewrix.flowloom.core.database.DatabaseCheckStage
import com.mewrix.flowloom.core.database.DatabaseCheckStatus
import com.mewrix.flowloom.core.database.DatabaseErrorCode

/**
 * 引导阶段数据库连接测试接口的响应结果。
 * - 网络数据库（如 PostgreSQL）返回版本号、待迁移数量及三阶段检查明细；
 * - 固定路径 SQLite 返回权限、文件是否存在以及是否已有存在的数据专项检查明细。
 *
 * @property success 所有检查是否全部校验通过
 * @property databaseVersion 目标数据库版本文本；未连通或 SQLite 模式下省略
 * @property pendingMigrations 待执行的 Flyway 迁移脚本数量；SQLite 模式下省略
 * @property checks 按执行顺序排列的分阶段检查明细（PostgreSQL 使用）
 * @property sqlite SQLite 固定文件专项检查结果；PostgreSQL 模式下省略
 * @property failureCode 首个失败阶段对应的业务错误码；全部通过时省略
 * @property failureMessage 首个失败阶段对应的本地化提示消息；全部通过时省略
 * @property failureDetail 首个失败阶段的底层诊断详情；全部通过时省略
 */
data class DatabaseTestResponse(
    val success: Boolean,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val databaseVersion: String? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val pendingMigrations: Int? = null,
    val checks: List<DatabaseCheckItemResponse> = emptyList(),
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val sqlite: SqliteInspectionResponse? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failureCode: DatabaseErrorCode? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failureMessage: String? = null,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val failureDetail: String? = null
)

/**
 * SQLite 固定存储文件（`{homeDir}/database/flowloom.db`）的检查结果明细。
 *
 * @property path 数据库文件绝对路径
 * @property exists 数据库文件当前是否存在
 * @property writable 当前进程对数据库文件或目标目录是否具备读写权限
 * @property hasExistingData 数据库文件是否已存在表结构或数据；文件不存在时为 false，无法读取或文件损坏时为 null
 */
data class SqliteInspectionResponse(
    val path: String,
    val exists: Boolean,
    val writable: Boolean,
    @JsonInclude(JsonInclude.Include.NON_NULL)
    val hasExistingData: Boolean? = null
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
