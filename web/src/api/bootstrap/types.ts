/**
 * 实例引导模块枚举常量与接口请求/响应类型契约，
 * 对应 Flowloom Core 的 bootstrap、database 与 instance 模块。
 */

import type {
  DatabaseErrorCode,
  InstanceErrorCode,
} from '@/api/bootstrap/errorCodes';

/** 保存在 Core 内存中的引导阶段，对应 BootstrapPhase。 */
export const BOOTSTRAP_PHASE = {
  EDITING: 'EDITING',
  CONFIRMING: 'CONFIRMING',
  UPGRADING: 'UPGRADING',
  INITIALIZED: 'INITIALIZED',
} as const;

export type BootstrapPhase =
  (typeof BOOTSTRAP_PHASE)[keyof typeof BOOTSTRAP_PHASE];

/** 引导向导中单个步骤的完成状态，对应 StepState。 */
export const STEP_STATE = {
  PENDING: 'PENDING',
  COMPLETED: 'COMPLETED',
} as const;

export type StepState = (typeof STEP_STATE)[keyof typeof STEP_STATE];

/** 引导任务流中的步骤标识常量。 */
export const BOOTSTRAP_STEP_ID = {
  DATABASE: 'database',
  INSTANCE: 'instance',
  CONFIRM: 'confirm',
} as const;

export type BootstrapStepId =
  (typeof BOOTSTRAP_STEP_ID)[keyof typeof BOOTSTRAP_STEP_ID];

/** 受支持的数据库类型，对应 DatabaseType。 */
export const DATABASE_TYPE = {
  POSTGRESQL: 'POSTGRESQL',
  SQLITE: 'SQLITE',
} as const;

export type DatabaseType = (typeof DATABASE_TYPE)[keyof typeof DATABASE_TYPE];

/** 数据库传输层 SSL/TLS 连接模式，对应 DatabaseSslMode。 */
export const DATABASE_SSL_MODE = {
  DISABLE: 'DISABLE',
  PREFER: 'PREFER',
  REQUIRE: 'REQUIRE',
  VERIFY_CA: 'VERIFY_CA',
  VERIFY_FULL: 'VERIFY_FULL',
} as const;

export type DatabaseSslMode =
  (typeof DATABASE_SSL_MODE)[keyof typeof DATABASE_SSL_MODE];

/** 数据库连接测试的分阶段检查标识，对应 DatabaseCheckStage。 */
export const DATABASE_CHECK_STAGE = {
  CONNECTIVITY: 'CONNECTIVITY',
  PERMISSIONS: 'PERMISSIONS',
  MIGRATION: 'MIGRATION',
} as const;

export type DatabaseCheckStage =
  (typeof DATABASE_CHECK_STAGE)[keyof typeof DATABASE_CHECK_STAGE];

/** 单项探测检查的执行结果状态，对应 DatabaseCheckStatus。 */
export const DATABASE_CHECK_STATUS = {
  PASSED: 'PASSED',
  FAILED: 'FAILED',
  SKIPPED: 'SKIPPED',
} as const;

export type DatabaseCheckStatus =
  (typeof DATABASE_CHECK_STATUS)[keyof typeof DATABASE_CHECK_STATUS];

/** 数据库步骤在状态快照中的脱敏草稿摘要，对应 DatabaseDraftSummary。 */
export interface DatabaseDraftSummary {
  readonly type: DatabaseType;
  readonly host: string;
  readonly port: number | null;
  readonly database: string;
  readonly schema: string | null;
  readonly username: string;
  /** 当前草稿绑定的随机占位密码（无需认证时为空串），用于回填表单并支持免密重测或保存。 */
  readonly password: string;
  readonly sslMode: DatabaseSslMode | null;
  readonly createIfMissing: boolean;
}

/** 实例访问 URL 步骤在状态快照中的草稿摘要，对应 InstanceDraftSummary。 */
export interface InstanceDraftSummary {
  readonly url: string;
}

/** 引导步骤在状态快照中的摘要信息，对应 SetupStepStatus。 */
export interface SetupStepStatus {
  readonly id: string;
  readonly order: number;
  readonly state: StepState;
  readonly editable: boolean;
  readonly dependsOn: readonly string[];
  readonly requiresRestart: boolean;
  readonly summary?: unknown;
}

/** GET /api/v1/bootstrap/status 引导状态快照响应体，对应 GetStatusResponse。 */
export interface BootstrapStatusResponse {
  readonly instanceId: string;
  readonly instanceUrl?: string | null;
  readonly phase: BootstrapPhase;
  readonly canConfirm: boolean;
  readonly steps: readonly SetupStepStatus[];
}

/** 单个受支持数据库类型的元数据描述，对应 SupportedDatabaseDescriptor。 */
export interface SupportedDatabaseDescriptor {
  readonly type: DatabaseType;
  readonly displayName: string;
  readonly defaultPort: number | null;
  readonly defaultSchema: string | null;
  readonly supportsNetwork: boolean;
  readonly supportsCredentials: boolean;
  readonly supportsSchema: boolean;
  readonly supportsCustomDatabase: boolean;
  readonly supportsCreateIfMissing: boolean;
  readonly fixedDatabasePath?: string | null;
  readonly minimumMajorVersion: number;
  readonly sslModes: readonly DatabaseSslMode[];
}

/** GET /api/v1/bootstrap/databases 受支持数据库列表响应体，对应 SupportedDatabasesResponse。 */
export interface SupportedDatabasesResponse {
  readonly databases: readonly SupportedDatabaseDescriptor[];
}

/** PUT /api/v1/bootstrap/database 与 POST /api/v1/bootstrap/database/test 请求体，对应 DatabaseConfigRequest。 */
export interface DatabaseConfigRequest {
  readonly type: DatabaseType;
  readonly host?: string | null;
  readonly port?: number | null;
  readonly database?: string | null;
  readonly schema?: string | null;
  readonly username?: string | null;
  readonly password?: string | null;
  readonly sslMode?: DatabaseSslMode | null;
  readonly createIfMissing?: boolean;
}

/** 单个数据库检查阶段的响应明细，对应 DatabaseCheckItemResponse。 */
export interface DatabaseCheckItemResponse {
  readonly stage: DatabaseCheckStage;
  readonly status: DatabaseCheckStatus;
  readonly errorCode?: DatabaseErrorCode;
  readonly message?: string;
  readonly detail?: string;
}

/** SQLite 固定路径数据库文件的专项检查结果，对应 SqliteInspectionResponse。 */
export interface SqliteInspectionResponse {
  readonly path: string;
  readonly exists: boolean;
  readonly writable: boolean;
  readonly hasExistingData?: boolean | null;
}

/** POST /api/v1/bootstrap/database/test 数据库连接测试响应体，对应 DatabaseTestResponse。 */
export interface DatabaseTestResponse {
  readonly success: boolean;
  readonly databaseVersion?: string;
  readonly pendingMigrations?: number | null;
  readonly checks: readonly DatabaseCheckItemResponse[];
  readonly sqlite?: SqliteInspectionResponse | null;
  readonly failureCode?: DatabaseErrorCode;
  readonly failureMessage?: string;
  readonly failureDetail?: string;
}

/** PUT /api/v1/bootstrap/instance 与 POST /api/v1/bootstrap/instance/test 请求体，对应 InstanceConfigRequest。 */
export interface InstanceConfigRequest {
  readonly url: string;
}

/** POST /api/v1/bootstrap/instance/test 实例 URL 可达性探测响应体，对应 InstanceTestResponse。 */
export interface InstanceTestResponse {
  readonly reachable: boolean;
  readonly normalizedUrl: string;
  readonly latencyMs: number;
  readonly errorCode?: InstanceErrorCode;
  readonly message?: string;
  readonly detail?: string;
}

/** POST /api/v1/bootstrap/confirm 请求体，对应 AdminAccountRequest。 */
export interface AdminAccountRequest {
  readonly username: string;
  readonly oldPassword: string;
  readonly newPassword: string;
  readonly confirmPassword: string;
}

/** POST /api/v1/bootstrap/confirm 响应体，对应 ConfirmBootstrapResponse。 */
export interface ConfirmBootstrapResponse {
  readonly restartRequired: boolean;
  readonly failedStep?: string;
}
