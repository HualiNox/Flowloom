/**
 * 普通环境变量管理接口，对应 Flowloom Core `/api/v1/variables` 模块。
 */

import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {apiRequest, ApiRequestError} from '@/api/common/httpClient';
import type {
  EffectiveWorkflowVariablesResponse,
  UpdateWorkflowVariableRequest,
  UpsertWorkflowVariableRequest,
  VariableScopeType,
  WorkflowVariableDto,
  WorkflowVariableListResponse,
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

export async function listWorkflowVariables(
  scopeType: VariableScopeType,
  scopeId?: string | null,
  signal?: AbortSignal,
): Promise<WorkflowVariableListResponse> {
  const params = new URLSearchParams();
  params.set('scopeType', scopeType);
  if (scopeType === 'WORKFLOW' && scopeId?.trim()) {
    params.set('scopeId', scopeId.trim());
  }
  const response = await apiRequest<WorkflowVariableListResponse>(
    `/api/v1/variables?${params.toString()}`,
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'workflow variables');
}

export async function listEffectiveWorkflowVariables(
  workflowId: string,
  signal?: AbortSignal,
): Promise<EffectiveWorkflowVariablesResponse> {
  const params = new URLSearchParams();
  params.set('workflowId', workflowId.trim());
  const response = await apiRequest<EffectiveWorkflowVariablesResponse>(
    `/api/v1/variables/effective?${params.toString()}`,
    {
      method: 'GET',
      signal,
    },
  );
  return requireData(response.data, 'effective workflow variables');
}

export async function upsertWorkflowVariable(
  request: UpsertWorkflowVariableRequest,
): Promise<WorkflowVariableDto> {
  const response = await apiRequest<WorkflowVariableDto>('/api/v1/variables', {
    method: 'PUT',
    body: request,
  });
  return requireData(response.data, 'upserted workflow variable');
}

export async function updateWorkflowVariable(
  id: string,
  request: UpdateWorkflowVariableRequest,
): Promise<WorkflowVariableDto> {
  const response = await apiRequest<WorkflowVariableDto>(
    `/api/v1/variables/${encodeURIComponent(id)}`,
    {
      method: 'PUT',
      body: request,
    },
  );
  return requireData(response.data, 'updated workflow variable');
}

export async function deleteWorkflowVariable(id: string): Promise<void> {
  await apiRequest<void>(`/api/v1/variables/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  });
}
