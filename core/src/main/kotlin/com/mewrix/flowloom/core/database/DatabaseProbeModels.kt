package com.mewrix.flowloom.core.database

/**
 * 数据库探测检查阶段标识。
 */
enum class DatabaseCheckStage {
    /** 网络连通性、身份认证与数据库版本检查 */
    CONNECTIVITY,

    /** 只读状态、Schema 权限及事务回滚 DDL/DML 权限探测 */
    PERMISSIONS,

    /** 空库/无历史残留数据检查及 Flyway 迁移脚本预检 */
    MIGRATION
}

/**
 * 单项探测检查的执行结果状态。
 */
enum class DatabaseCheckStatus {
    /** 检查通过 */
    PASSED,

    /** 检查失败 */
    FAILED,

    /** 因前置检查未通过而跳过执行 */
    SKIPPED
}

/**
 * 单阶段数据库检查明细。
 *
 * @property stage 检查所属阶段
 * @property status 检查状态
 * @property errorCode 检查失败时的业务错误码；通过或跳过时为 null
 * @property detail 检查结果详情或补充诊断说明
 */
data class DatabaseCheckItem(
    val stage: DatabaseCheckStage,
    val status: DatabaseCheckStatus,
    val errorCode: DatabaseErrorCode? = null,
    val detail: String? = null
)

/**
 * SQLite 固定存储位置（`{homeDir}/database/flowloom.db`）的专项状态检查结果。
 *
 * @property path SQLite 数据库文件绝对路径
 * @property exists 数据库文件当前是否存在
 * @property writable 当前进程对数据库文件（或目标父目录）是否具备可写权限
 * @property hasExistingData 数据库文件中是否已包含现有表或数据对象；文件无法打开时为 null
 */
data class SqliteProbeDetails(
    val path: String,
    val exists: Boolean,
    val writable: Boolean,
    val hasExistingData: Boolean? = null
)

/**
 * 数据库探测结果封装。
 *
 * @property success 所有必要检查是否全部通过
 * @property databaseVersion 识别到的目标数据库版本文本；未连通或不展示时为 null
 * @property pendingMigrations 待执行的 Flyway 迁移脚本数量；不展示时为 null
 * @property checks 按阶段顺序记录的检查明细（PostgreSQL 使用）
 * @property sqlite SQLite 固定文件专项检查结果；非 SQLite 时为 null
 * @property failureCode 首个失败检查对应的业务错误码；全部通过时为 null
 * @property failureDetail 首个失败检查的详细原因；全部通过时为 null
 */
data class DatabaseProbeResult(
    val success: Boolean,
    val databaseVersion: String? = null,
    val pendingMigrations: Int? = null,
    val checks: List<DatabaseCheckItem> = emptyList(),
    val sqlite: SqliteProbeDetails? = null,
    val failureCode: DatabaseErrorCode? = null,
    val failureDetail: String? = null
)
