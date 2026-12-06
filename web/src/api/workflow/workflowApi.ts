/**
 * 工作流编排与执行引擎接口，对应 Flowloom Core `/api/v1/workflows` 模块。
 */

import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {
  apiRequest,
  ApiRequestError,
  buildAuthHeaders,
  resolveApiPath,
} from '@/api/common/httpClient';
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
 * 基于 `fetch` + `ReadableStream` 订阅单次工作流运行的 SSE 实时事件流（步骤状态 + 终端日志分片）。
 * 相比原生 `EventSource`，支持自动携带 `Authorization: Bearer` 请求头与动态 Core 地址。
 * 返回清理函数，调用后立即中止请求并停止重连。
 */
export function subscribeWorkflowRunStream(
  runId: string,
  handlers: WorkflowRunStreamHandlers,
): () => void {
  const url = resolveApiPath(
    `/api/v1/workflows/runs/${encodeURIComponent(runId)}/stream`,
  );
  let closed = false;
  let activeController: AbortController | null = null;
  let reconnectTimer: ReturnType<typeof setTimeout> | null = null;

  const clearReconnectTimer = () => {
    if (reconnectTimer !== null) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
  };

  const close = () => {
    if (closed) {
      return;
    }
    closed = true;
    clearReconnectTimer();
    if (activeController) {
      activeController.abort();
      activeController = null;
    }
  };

  const dispatchSseEvent = (eventName: string, rawData: string) => {
    if (closed) {
      return;
    }
    if (eventName === 'snapshot') {
      try {
        const payload = JSON.parse(rawData) as WorkflowRunStreamSnapshotPayload;
        handlers.onSnapshot?.(payload);
      } catch {
        // 忽略异常畸形帧
      }
      return;
    }
    if (eventName === 'step') {
      try {
        const payload = JSON.parse(rawData) as {run: ExecutionRun};
        if (payload.run) {
          handlers.onStep?.(payload.run);
        }
      } catch {
        // 忽略异常畸形帧
      }
      return;
    }
    if (eventName === 'log') {
      try {
        const chunk = JSON.parse(rawData) as StepLogChunk;
        handlers.onLog?.(chunk);
      } catch {
        // 忽略异常畸形帧
      }
      return;
    }
    if (eventName === 'done') {
      try {
        const payload = JSON.parse(rawData) as {run: ExecutionRun};
        if (payload.run) {
          handlers.onDone?.(payload.run);
        }
      } catch {
        // 忽略异常畸形帧
      } finally {
        close();
      }
    }
  };

  const scheduleReconnect = () => {
    if (closed) {
      return;
    }
    clearReconnectTimer();
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      if (!closed) {
        void connect();
      }
    }, 2000);
  };

  const connect = async () => {
    if (closed) {
      return;
    }
    const controller = new AbortController();
    activeController = controller;

    let shouldReconnect = false;
    try {
      const response = await fetch(url, {
        method: 'GET',
        credentials: 'include',
        headers: buildAuthHeaders({
          Accept: 'text/event-stream',
          'Cache-Control': 'no-cache',
        }),
        signal: controller.signal,
      });

      if (closed || controller.signal.aborted) {
        return;
      }

      if (!response.ok || !response.body) {
        handlers.onError?.(new Event('error'));
        if (response.status >= 500 || response.status === 0) {
          shouldReconnect = true;
        }
        return;
      }

      handlers.onOpen?.();

      const reader = response.body.getReader();
      const decoder = new TextDecoder('utf-8');
      let lineBuffer = '';
      let eventName = 'message';
      let dataLines: string[] = [];

      const processLine = (rawLine: string) => {
        const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine;
        if (line === '') {
          if (dataLines.length > 0) {
            dispatchSseEvent(eventName, dataLines.join('\n'));
          }
          eventName = 'message';
          dataLines = [];
          return;
        }
        if (line.startsWith(':')) {
          return;
        }
        const colonIdx = line.indexOf(':');
        const field = colonIdx === -1 ? line : line.slice(0, colonIdx);
        let value = colonIdx === -1 ? '' : line.slice(colonIdx + 1);
        if (value.startsWith(' ')) {
          value = value.slice(1);
        }
        if (field === 'event') {
          eventName = value || 'message';
        } else if (field === 'data') {
          dataLines.push(value);
        }
      };

      while (!closed) {
        const {done, value} = await reader.read();
        if (done) {
          break;
        }
        lineBuffer += decoder.decode(value, {stream: true});
        let newlineIdx = lineBuffer.indexOf('\n');
        while (newlineIdx !== -1) {
          const line = lineBuffer.slice(0, newlineIdx);
          lineBuffer = lineBuffer.slice(newlineIdx + 1);
          processLine(line);
          if (closed) {
            return;
          }
          newlineIdx = lineBuffer.indexOf('\n');
        }
      }

      lineBuffer += decoder.decode();
      if (lineBuffer.length > 0 && !closed) {
        processLine(lineBuffer);
        if (!closed && dataLines.length > 0) {
          dispatchSseEvent(eventName, dataLines.join('\n'));
        }
      }

      if (!closed) {
        handlers.onError?.(new Event('error'));
        shouldReconnect = true;
      }
    } catch {
      if (!closed && !controller.signal.aborted) {
        handlers.onError?.(new Event('error'));
        shouldReconnect = true;
      }
    } finally {
      if (activeController === controller) {
        activeController = null;
      }
      if (shouldReconnect && !closed) {
        scheduleReconnect();
      }
    }
  };

  void connect();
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
