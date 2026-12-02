/**
 * Agent 设备注册管理接口，对应 Flowloom Core 的 agent 模块。
 */

import type {
  AddAgentRegistrationResponse,
  AgentRegistrationStatusResponse,
} from '@/api/agent/types';
import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {apiRequest, ApiRequestError} from '@/api/common/httpClient';

/**
 * 创建一次性临时设备注册 Token，并返回当前实例对外访问基础 URL。
 * 该接口受 AuthFilter 与 BootstrapFilter 保护，要求管理员已登录且实例已完成引导。
 */
export async function createAgentRegistration(): Promise<AddAgentRegistrationResponse> {
  const response = await apiRequest<AddAgentRegistrationResponse>(
    '/api/v1/agent/add',
    {
      method: 'POST',
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing agent registration payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 查询临时设备注册 Token 的当前状态（PENDING / USED / EXPIRED），供前端轮询使用。
 */
export async function getAgentRegistrationStatus(
  token: string,
  signal?: AbortSignal,
): Promise<AgentRegistrationStatusResponse> {
  const encodedToken = encodeURIComponent(token);
  const response = await apiRequest<AgentRegistrationStatusResponse>(
    `/api/v1/agent/register/add/${encodedToken}/status`,
    {
      method: 'GET',
      signal,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing agent registration status payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}
