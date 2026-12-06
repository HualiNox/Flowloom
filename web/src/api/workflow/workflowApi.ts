/**
 * 工作流编排与执行引擎接口，对应 Flowloom Core `/api/v1/workflows` 模块。
 */

import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {apiRequest, ApiRequestError} from '@/api/common/httpClient';
import type {
  CancelWorkflowRunResponse,
  ExecutionRun,
  PublishWorkflowEventResponse,
  RunWorkflowRequest,
  SaveWorkflowRequest,
  ValidateWorkflowScriptResponse,
  WorkflowHistoryResponse,
  WorkflowListResponse,
  WorkflowRuntimeDtsResponse,
  WorkflowSecretItem,
  WorkflowSecretListResponse,
  WorkflowSummary,
} from '@/api/workflow/types';

function requireData<T>(data: T | undefined, label: string): T {
  if (data === undefined) {
    throw new ApiRequestError({
      message: `Missing ${label} payload`,
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }
  return data;
}

/**
 * 获取 Core 服务端下发的工作流脚本运行时 TypeScript 类型声明（.d.ts）。
 */
export async function getWorkflowRuntimeDts(
  signal?: AbortSignal,
): Promise<WorkflowRuntimeDtsResponse> {
  const response = await apiRequest<WorkflowRuntimeDtsResponse>(
    '/api/v1/workflows/runtime/dts',
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow runtime dts');
}

export async function listWorkflows(
  signal?: AbortSignal,
): Promise<WorkflowListResponse> {
  const response = await apiRequest<WorkflowListResponse>(
    '/api/v1/workflows',
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow list');
}

export async function getWorkflow(
  workflowId: string,
  signal?: AbortSignal,
): Promise<WorkflowSummary> {
  const response = await apiRequest<WorkflowSummary>(
    `/api/v1/workflows/${encodeURIComponent(workflowId)}`,
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow detail');
}

export async function createWorkflow(
  request: SaveWorkflowRequest,
): Promise<WorkflowSummary> {
  const response = await apiRequest<WorkflowSummary>('/api/v1/workflows', {
    method: 'POST',
    body: request,
  });
  return requireData(response.data, 'created workflow');
}

export async function saveWorkflow(
  workflowId: string,
  request: SaveWorkflowRequest,
): Promise<WorkflowSummary> {
  const response = await apiRequest<WorkflowSummary>(
    `/api/v1/workflows/${encodeURIComponent(workflowId)}`,
    {
      method: 'PUT',
      body: request,
    },
  );
  return requireData(response.data, 'saved workflow');
}

export async function deleteWorkflow(workflowId: string): Promise<void> {
  await apiRequest<void>(
    `/api/v1/workflows/${encodeURIComponent(workflowId)}`,
    {
      method: 'DELETE',
    },
  );
}

export async function setWorkflowEnabled(
  workflowId: string,
  enabled: boolean,
): Promise<WorkflowSummary> {
  const response = await apiRequest<WorkflowSummary>(
    `/api/v1/workflows/${encodeURIComponent(workflowId)}/enabled`,
    {
      method: 'PATCH',
      body: {enabled},
    },
  );
  return requireData(response.data, 'updated workflow state');
}

export async function runWorkflow(
  workflowId: string,
  request?: RunWorkflowRequest,
): Promise<ExecutionRun> {
  const response = await apiRequest<ExecutionRun>(
    `/api/v1/workflows/${encodeURIComponent(workflowId)}/run`,
    {
      method: 'POST',
      body: request ?? {},
    },
  );
  return requireData(response.data, 'execution run');
}

export async function getWorkflowRuns(
  workflowId: string,
  limit = 30,
  signal?: AbortSignal,
): Promise<WorkflowHistoryResponse> {
  const response = await apiRequest<WorkflowHistoryResponse>(
    `/api/v1/workflows/${encodeURIComponent(workflowId)}/runs?limit=${limit}`,
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow runs');
}

export async function getWorkflowRun(
  runId: string,
  signal?: AbortSignal,
): Promise<ExecutionRun> {
  const response = await apiRequest<ExecutionRun>(
    `/api/v1/workflows/runs/${encodeURIComponent(runId)}`,
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow run');
}

export async function cancelWorkflowRun(
  runId: string,
): Promise<CancelWorkflowRunResponse> {
  const response = await apiRequest<CancelWorkflowRunResponse>(
    `/api/v1/workflows/runs/${encodeURIComponent(runId)}/cancel`,
    {
      method: 'POST',
    },
  );
  return requireData(response.data, 'cancel run');
}

export async function validateWorkflowScript(
  script: string,
  sourceName?: string,
): Promise<ValidateWorkflowScriptResponse> {
  const response = await apiRequest<ValidateWorkflowScriptResponse>(
    '/api/v1/workflows/validate',
    {
      method: 'POST',
      body: {script, sourceName},
    },
  );
  return requireData(response.data, 'script validation');
}

export async function publishWorkflowEvent(
  eventType: string,
  payload: Record<string, unknown> = {},
): Promise<PublishWorkflowEventResponse> {
  const response = await apiRequest<PublishWorkflowEventResponse>(
    '/api/v1/workflows/events',
    {
      method: 'POST',
      body: {eventType, payload},
    },
  );
  return requireData(response.data, 'published event');
}

/**
 * 列出已配置的工作流加密密钥元数据（仅名称与更新时间）。
 */
export async function listWorkflowSecrets(
  signal?: AbortSignal,
): Promise<WorkflowSecretListResponse> {
  const response = await apiRequest<WorkflowSecretListResponse>(
    '/api/v1/workflows/secrets',
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow secrets');
}

/**
 * 新增或覆盖指定名称的工作流加密密钥。
 */
export async function putWorkflowSecret(
  name: string,
  value: string,
): Promise<WorkflowSecretItem> {
  const response = await apiRequest<WorkflowSecretItem>(
    `/api/v1/workflows/secrets/${encodeURIComponent(name)}`,
    {
      method: 'PUT',
      body: {value},
    },
  );
  return requireData(response.data, 'saved workflow secret');
}

/**
 * 删除指定名称的工作流加密密钥。
 */
export async function deleteWorkflowSecret(name: string): Promise<void> {
  await apiRequest<void>(
    `/api/v1/workflows/secrets/${encodeURIComponent(name)}`,
    {
      method: 'DELETE',
    },
  );
}
