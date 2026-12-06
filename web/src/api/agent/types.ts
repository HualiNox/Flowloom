/**
 * Agent 设备注册与管理业务枚举常量及接口响应类型契约，
 * 对应 Flowloom Core 的 `/api/v1/agents` 模块。
 */

/** 临时注册 Token 的当前生命周期状态，对应 AgentRegistrationStatus。 */
export const AGENT_REGISTRATION_STATUS = {
  PENDING: 'PENDING',
  USED: 'USED',
  EXPIRED: 'EXPIRED',
} as const;

export type AgentRegistrationStatus =
  (typeof AGENT_REGISTRATION_STATUS)[keyof typeof AGENT_REGISTRATION_STATUS];

/** Agent 当前主连接传输形态，对应 AgentTransport。 */
export const AGENT_TRANSPORT = {
  WS: 'WS',
  HTTP: 'HTTP',
  OFFLINE: 'OFFLINE',
} as const;

export type AgentTransport =
  (typeof AGENT_TRANSPORT)[keyof typeof AGENT_TRANSPORT];

/** POST /api/v1/agents/registrations 创建临时注册凭证响应体，对应 AddAgentRegistrationResponse。 */
export interface AddAgentRegistrationResponse {
  readonly token: string;
  readonly url: string;
}

/** GET /api/v1/agents/registrations/{token}/status 查询 Token 状态响应体，对应 AgentRegistrationStatusResponse。 */
export interface AgentRegistrationStatusResponse {
  readonly status: AgentRegistrationStatus;
  /** 当 status 为 USED 时由 Core 返回已完成注册的设备 ID，供前端跳转设备详情页。 */
  readonly agentId?: string | null;
}

/** Agent 最新系统状态快照响应数据，对应 AgentSnapshotResponse。 */
export interface AgentSnapshot {
  readonly cpuUsagePercent: number;
  readonly memoryTotalBytes: number;
  readonly memoryUsedBytes: number;
  readonly diskTotalBytes: number;
  readonly diskUsedBytes: number;
  readonly processCount: number;
  readonly networkRxBytes: number;
  readonly networkTxBytes: number;
  readonly networkRxRateBps: number;
  readonly networkTxRateBps: number;
  readonly updatedAt: string | null;
}

/** 已注册 Agent 设备概要与详情数据，对应 AgentResponse。 */
export interface AgentItem {
  readonly id: string;
  readonly hostname: string | null;
  readonly tag: string | null;
  readonly agentVersion: string | null;
  readonly os: string | null;
  readonly arch: string | null;
  readonly fingerprint: string | null;
  readonly isDefault?: boolean;
  readonly online?: boolean;
  readonly transport?: AgentTransport;
  readonly createdAt: string | null;
  readonly updatedAt: string | null;
  readonly lastHeartbeatAt: string | null;
  readonly snapshot: AgentSnapshot | null;
}

/** GET /api/v1/agents 查询已注册 Agent 列表响应体，对应 AgentListResponse。 */
export interface AgentListResponse {
  readonly agents: readonly AgentItem[];
  readonly defaultAgentId?: string | null;
}

/** PUT /api/v1/agents/default 设置或清除默认执行 Agent 请求体，对应 SetDefaultAgentRequest。 */
export interface SetDefaultAgentRequest {
  readonly agentId: string | null;
}

/** GET/PUT /api/v1/agents/default 默认执行 Agent 响应体，对应 DefaultAgentResponse。 */
export interface DefaultAgentResponse {
  readonly agentId: string | null;
  readonly agent: AgentItem | null;
}
