/**
 * 实例引导业务接口，对应 Flowloom Core 的 bootstrap、database 与 instance 模块。
 */

import type {
  AdminAccountRequest,
  BootstrapStatusResponse,
  ConfirmBootstrapResponse,
  DatabaseConfigRequest,
  DatabaseTestResponse,
  InstanceConfigRequest,
  InstanceTestResponse,
  SupportedDatabasesResponse,
} from '@/api/bootstrap/types';
import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {apiRequest, ApiRequestError} from '@/api/common/httpClient';

/**
 * 获取当前内存中的引导状态快照。
 * 该接口受 AuthInterceptor 保护，调用前需持有有效的管理员会话 Cookie。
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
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
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}
