/**
 * 工作流编排与执行引擎接口，对应 Flowloom Core `/api/v1/workflows` 模块。
 */

import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {apiRequest, ApiRequestError} from '@/api/common/httpClient';
import type {
  CancelWorkflowRunResponse,
  ExecutionRun,
  RunWorkflowRequest,
  SaveWorkflowRequest,
  StepLogChunk,
  ValidateWorkflowScriptResponse,
  WorkflowHistoryResponse,
  WorkflowListResponse,
  WorkflowRunLogsResponse,
  WorkflowRunStreamSnapshotPayload,
  WorkflowRuntimeDtsResponse,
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

export async function getWorkflowRunLogs(
  runId: string,
  options?: {
    afterSeq?: number;
    stepIndex?: number;
    signal?: AbortSignal;
  },
): Promise<WorkflowRunLogsResponse> {
  const params = new URLSearchParams();
  if (options?.afterSeq !== undefined && options.afterSeq > 0) {
    params.set('afterSeq', String(options.afterSeq));
  }
  if (options?.stepIndex !== undefined) {
    params.set('stepIndex', String(options.stepIndex));
  }
  const qs = params.toString();
  const url = `/api/v1/workflows/runs/${encodeURIComponent(runId)}/logs${qs ? `?${qs}` : ''}`;
  const response = await apiRequest<WorkflowRunLogsResponse>(url, {
    method: 'GET',
    signal: options?.signal,
  });
  return requireData(response.data, 'workflow run logs');
}

export interface WorkflowRunStreamHandlers {
  onOpen?: () => void;
  onSnapshot?: (payload: WorkflowRunStreamSnapshotPayload) => void;
  onStep?: (run: ExecutionRun) => void;
  onLog?: (chunk: StepLogChunk) => void;
  onDone?: (run: ExecutionRun) => void;
  onError?: (event: Event) => void;
}

/**
 * 订阅单次工作流运行的 SSE 实时事件流（步骤状态 + 终端日志分片）。
 * 返回清理函数，调用后立即关闭 EventSource。
 */
export function subscribeWorkflowRunStream(
  runId: string,
  handlers: WorkflowRunStreamHandlers,
): () => void {
  const url = `/api/v1/workflows/runs/${encodeURIComponent(runId)}/stream`;
  const source = new EventSource(url, {withCredentials: true});
  let closed = false;

  const close = () => {
    if (!closed) {
      closed = true;
      source.close();
    }
  };

  source.onopen = () => {
    if (!closed) {
      handlers.onOpen?.();
    }
  };

  source.addEventListener('snapshot', (event) => {
    if (closed) return;
    try {
      const payload = JSON.parse(
        (event as MessageEvent<string>).data,
      ) as WorkflowRunStreamSnapshotPayload;
      handlers.onSnapshot?.(payload);
    } catch {
      // 忽略异常畸形帧
    }
  });

  source.addEventListener('step', (event) => {
    if (closed) return;
    try {
      const payload = JSON.parse(
        (event as MessageEvent<string>).data,
      ) as {run: ExecutionRun};
      if (payload.run) {
        handlers.onStep?.(payload.run);
      }
    } catch {
      // 忽略异常畸形帧
    }
  });

  source.addEventListener('log', (event) => {
    if (closed) return;
    try {
      const chunk = JSON.parse(
        (event as MessageEvent<string>).data,
      ) as StepLogChunk;
      handlers.onLog?.(chunk);
    } catch {
      // 忽略异常畸形帧
    }
  });

  source.addEventListener('done', (event) => {
    if (closed) return;
    try {
      const payload = JSON.parse(
        (event as MessageEvent<string>).data,
      ) as {run: ExecutionRun};
      if (payload.run) {
        handlers.onDone?.(payload.run);
      }
    } catch {
      // 忽略异常畸形帧
    } finally {
      close();
    }
  });

  source.onerror = (event) => {
    if (!closed) {
      handlers.onError?.(event);
    }
  };

  return close;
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
