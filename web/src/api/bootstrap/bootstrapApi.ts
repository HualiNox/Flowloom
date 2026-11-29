/**
 * 实例引导业务接口与契约，对应 Flowloom Core 的 bootstrap、database 与 instance 模块。
 */

import {apiRequest, ApiRequestError} from '@/api/common/httpClient';

/** 引导相关业务错误码，对应 BootstrapErrorCode。 */
export const BOOTSTRAP_ERROR_CODE = {
  INSTANCE_NOT_INITIALIZED: 'INSTANCE_NOT_INITIALIZED',
  INSTANCE_ALREADY_INITIALIZED: 'INSTANCE_ALREADY_INITIALIZED',
  STEP_NOT_READY: 'STEP_NOT_READY',
  BOOTSTRAP_CONFIRMING: 'BOOTSTRAP_CONFIRMING',
  BOOTSTRAP_INCOMPLETE: 'BOOTSTRAP_INCOMPLETE',
  CONFIRM_FAILED: 'CONFIRM_FAILED',
} as const;

export type BootstrapErrorCode =
  (typeof BOOTSTRAP_ERROR_CODE)[keyof typeof BOOTSTRAP_ERROR_CODE];

/** 数据库配置、探测与迁移预检业务错误码，对应 DatabaseErrorCode。 */
export const DATABASE_ERROR_CODE = {
  DATABASE_INVALID_CONFIG: 'DATABASE_INVALID_CONFIG',
  DATABASE_CONNECTION_FAILED: 'DATABASE_CONNECTION_FAILED',
  DATABASE_AUTH_FAILED: 'DATABASE_AUTH_FAILED',
  DATABASE_NOT_FOUND: 'DATABASE_NOT_FOUND',
  DATABASE_VERSION_UNSUPPORTED: 'DATABASE_VERSION_UNSUPPORTED',
  DATABASE_READ_ONLY: 'DATABASE_READ_ONLY',
  DATABASE_PERMISSION_DENIED: 'DATABASE_PERMISSION_DENIED',
  DATABASE_SCHEMA_NOT_EMPTY: 'DATABASE_SCHEMA_NOT_EMPTY',
  DATABASE_MIGRATION_VALIDATION_FAILED: 'DATABASE_MIGRATION_VALIDATION_FAILED',
  DATABASE_MIGRATION_HISTORY_FAILED: 'DATABASE_MIGRATION_HISTORY_FAILED',
} as const;

export type DatabaseErrorCode =
  (typeof DATABASE_ERROR_CODE)[keyof typeof DATABASE_ERROR_CODE];

/** 实例 URL 配置与可达性探测业务错误码，对应 InstanceErrorCode。 */
export const INSTANCE_ERROR_CODE = {
  INSTANCE_INVALID_URL: 'INSTANCE_INVALID_URL',
  INSTANCE_URL_UNREACHABLE: 'INSTANCE_URL_UNREACHABLE',
  INSTANCE_URL_TLS_FAILED: 'INSTANCE_URL_TLS_FAILED',
  INSTANCE_URL_MISMATCH: 'INSTANCE_URL_MISMATCH',
} as const;

export type InstanceErrorCode =
  (typeof INSTANCE_ERROR_CODE)[keyof typeof INSTANCE_ERROR_CODE];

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

/** 受支持的数据库类型，对应 DatabaseType。 */
export const DATABASE_TYPE = {
  POSTGRESQL: 'POSTGRESQL',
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
  readonly port: number;
  readonly database: string;
  readonly schema: string;
  readonly username: string;
  /** 当前草稿绑定的随机占位密码，用于回填表单并支持免密重测或保存。 */
  readonly password: string;
  readonly sslMode: DatabaseSslMode;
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
  readonly defaultPort: number;
  readonly defaultSchema: string | null;
  readonly supportsSchema: boolean;
  readonly supportsCreateIfMissing: boolean;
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
  readonly host: string;
  readonly port?: number | null;
  readonly database: string;
  readonly schema?: string | null;
  readonly username: string;
  readonly password: string;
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

/** POST /api/v1/bootstrap/database/test 数据库连接测试响应体，对应 DatabaseTestResponse。 */
export interface DatabaseTestResponse {
  readonly success: boolean;
  readonly databaseVersion?: string;
  readonly pendingMigrations: number;
  readonly checks: readonly DatabaseCheckItemResponse[];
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

/**
 * 获取当前内存中的引导状态快照。
 * 该接口受 AuthFilter 保护，调用前需持有有效的管理员会话 Cookie。
 */
export async function getBootstrapStatus(): Promise<BootstrapStatusResponse> {
  const response = await apiRequest<BootstrapStatusResponse>(
    '/api/v1/bootstrap/status',
    {
      method: 'GET',
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing bootstrap status payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}

/**
 * 获取当前 Core 支持的数据库类型及默认连接元数据目录。
 * 该接口受 BootstrapFilter 保护，仅在实例未初始化前允许访问。
 */
export async function getSupportedDatabases(): Promise<SupportedDatabasesResponse> {
  const response = await apiRequest<SupportedDatabasesResponse>(
    '/api/v1/bootstrap/databases',
    {
      method: 'GET',
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing supported databases payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}

/**
 * 执行数据库连接测试（连通性、权限、空库与迁移预检），不保存草稿也不留下测试残留。
 */
export async function testDatabaseConnection(
  payload: DatabaseConfigRequest,
): Promise<DatabaseTestResponse> {
  const response = await apiRequest<DatabaseTestResponse>(
    '/api/v1/bootstrap/database/test',
    {
      method: 'POST',
      body: payload,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing database test payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}

/**
 * 校验并预检数据库配置后保存引导草稿（密码将在 Core 侧加密后暂存内存，不落盘）。
 * 升级阶段下缺失该步骤时直接落盘并返回最新状态快照。
 */
export async function saveDatabaseDraft(
  payload: DatabaseConfigRequest,
): Promise<BootstrapStatusResponse> {
  const response = await apiRequest<BootstrapStatusResponse>(
    '/api/v1/bootstrap/database',
    {
      method: 'PUT',
      body: payload,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing bootstrap status payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}

/**
 * 测试实例对外访问 URL 是否对后端可达：由 Core 请求 `<url>/api/v1/instance/ping`
 * 并校验实例 ID 与随机挑战令牌，不保存草稿。
 */
export async function testInstanceUrl(
  payload: InstanceConfigRequest,
): Promise<InstanceTestResponse> {
  const response = await apiRequest<InstanceTestResponse>(
    '/api/v1/bootstrap/instance/test',
    {
      method: 'POST',
      body: payload,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing instance test payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}

/**
 * 校验实例对外访问 URL 并执行后端可达性预检，通过后保存为引导草稿；
 * 升级阶段下缺失该步骤时直接落盘并返回最新状态快照。
 */
export async function saveInstanceDraft(
  payload: InstanceConfigRequest,
): Promise<BootstrapStatusResponse> {
  const response = await apiRequest<BootstrapStatusResponse>(
    '/api/v1/bootstrap/instance',
    {
      method: 'PUT',
      body: payload,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing bootstrap status payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}

/**
 * 提交管理员账号重置凭据并确认引导：将所有草稿与管理员账号持久化，
 * 成功后服务端会清除当前会话 Cookie，前端需引导用户使用新凭据重新登录。
 */
export async function confirmBootstrap(
  payload: AdminAccountRequest,
): Promise<ConfirmBootstrapResponse> {
  const response = await apiRequest<ConfirmBootstrapResponse>(
    '/api/v1/bootstrap/confirm',
    {
      method: 'POST',
      body: payload,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing confirm bootstrap payload',
      status: 200,
      code: 'INVALID_RESPONSE',
    });
  }

  return response.data;
}
