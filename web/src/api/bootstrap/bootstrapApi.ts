/**
 * 实例引导业务接口与契约，对应 Flowloom Core 的 bootstrap 模块。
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

/** 保存在 Core 内存中的引导阶段，对应 BootstrapPhase。 */
export const BOOTSTRAP_PHASE = {
  EDITING: 'EDITING',
  CONFIRMING: 'CONFIRMING',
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
  readonly phase: BootstrapPhase;
  readonly canConfirm: boolean;
  readonly steps: readonly SetupStepStatus[];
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
