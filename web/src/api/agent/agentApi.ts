/**
 * Agent 设备注册与管理接口，对应 Flowloom Core 的管理员侧 `/api/v1/agents` 模块。
 */

import type {
  AddAgentRegistrationResponse,
  AgentItem,
  AgentListResponse,
  AgentRegistrationStatusResponse,
  DefaultAgentResponse,
  SetDefaultAgentRequest,
} from '@/api/agent/types';
import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {apiRequest, ApiRequestError} from '@/api/common/httpClient';

/**
 * 创建一次性临时设备注册 Token，并返回当前实例对外访问基础 URL。
 * 该接口受 AuthInterceptor 与 BootstrapFilter 保护，要求管理员已登录且实例已完成引导。
 */
export async function createAgentRegistration(): Promise<AddAgentRegistrationResponse> {
  const response = await apiRequest<AddAgentRegistrationResponse>(
    '/api/v1/agents/registrations',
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
    `/api/v1/agents/registrations/${encodedToken}/status`,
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

/**
 * 查询当前实例下所有已注册的 Agent 设备列表。
 */
export async function listAgents(
  signal?: AbortSignal,
): Promise<AgentListResponse> {
  const response = await apiRequest<AgentListResponse>('/api/v1/agents', {
    method: 'GET',
    signal,
  });

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing agent list payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 查询当前配置的默认执行 Agent 设备。
 */
export async function getDefaultAgent(
  signal?: AbortSignal,
): Promise<DefaultAgentResponse> {
  const response = await apiRequest<DefaultAgentResponse>(
    '/api/v1/agents/default',
    {
      method: 'GET',
      signal,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing default agent payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 设置默认执行 Agent（传 null 表示清除当前默认设置）。
 */
export async function setDefaultAgent(
  agentId: string | null,
): Promise<DefaultAgentResponse> {
  const payload: SetDefaultAgentRequest = {agentId};
  const response = await apiRequest<DefaultAgentResponse>(
    '/api/v1/agents/default',
    {
      method: 'PUT',
      body: payload,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing default agent payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 清除当前默认执行 Agent 设置。
 */
export async function clearDefaultAgent(): Promise<void> {
  await apiRequest<void>('/api/v1/agents/default', {
    method: 'DELETE',
  });
}

/**
 * 按唯一标识查询单个已注册 Agent 设备详情。
 */
export async function getAgent(
  agentId: string,
  signal?: AbortSignal,
): Promise<AgentItem> {
  const encodedAgentId = encodeURIComponent(agentId);
  const response = await apiRequest<AgentItem>(
    `/api/v1/agents/${encodedAgentId}`,
    {
      method: 'GET',
      signal,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing agent detail payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 删除指定已注册 Agent 设备记录。
 */
export async function deleteAgent(agentId: string): Promise<void> {
  const encodedAgentId = encodeURIComponent(agentId);
  await apiRequest<void>(`/api/v1/agents/${encodedAgentId}`, {
    method: 'DELETE',
  });
}
