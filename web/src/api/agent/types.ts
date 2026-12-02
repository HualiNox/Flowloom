/**
 * Agent 设备注册业务枚举常量与接口响应类型契约，
 * 对应 Flowloom Core 的 agent 模块。
 */

/** 临时注册 Token 的当前生命周期状态，对应 AgentRegistrationStatus。 */
export const AGENT_REGISTRATION_STATUS = {
  PENDING: 'PENDING',
  USED: 'USED',
  EXPIRED: 'EXPIRED',
} as const;

export type AgentRegistrationStatus =
  (typeof AGENT_REGISTRATION_STATUS)[keyof typeof AGENT_REGISTRATION_STATUS];

/** POST /api/v1/agent/add 创建临时注册凭证响应体，对应 AddAgentRegistrationResponse。 */
export interface AddAgentRegistrationResponse {
  readonly token: string;
  readonly url: string;
}

/** GET /api/v1/agent/register/add/{token}/status 查询 Token 状态响应体，对应 AgentRegistrationStatusResponse。 */
export interface AgentRegistrationStatusResponse {
  readonly status: AgentRegistrationStatus;
  /** 当 status 为 USED 时由 Core 返回已完成注册的设备 ID，供前端跳转设备详情页。 */
  readonly agentId?: string | null;
}
