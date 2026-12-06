/** Agent 最新系统运行态快照 */
interface WorkflowAgentSnapshot {
  readonly cpuUsagePercent: number;
  readonly memoryTotalBytes: number;
  readonly memoryUsedBytes: number;
  readonly memoryUsagePercent: number;
  readonly diskTotalBytes: number;
  readonly diskUsedBytes: number;
  readonly diskUsagePercent: number;
  readonly processCount: number;
  readonly networkRxBytes: number;
  readonly networkTxBytes: number;
  readonly networkRxRateBps: number;
  readonly networkTxRateBps: number;
  readonly updatedAt: string | null;
}

/** 已配对 Agent 设备信息与实时状态 */
interface WorkflowAgentInfo {
  readonly id: string;
  readonly hostname: string | null;
  readonly tag: string | null;
  readonly agentVersion: string | null;
  readonly os: string | null;
  readonly arch: string | null;
  /** 是否为未指定目标设备时使用的默认执行 Agent */
  readonly isDefault: boolean;
  readonly online: boolean;
  readonly transport: 'WS' | 'HTTP' | 'OFFLINE';
  readonly lastHeartbeatAt: string | null;
  readonly snapshot: WorkflowAgentSnapshot | null;
}

/** Agent 列表查询过滤条件 */
interface WorkflowAgentFilter {
  /** 仅返回在线或离线设备 */
  online?: boolean;
  /** 按标签精确匹配 */
  tag?: string;
  /** 按操作系统匹配（不区分大小写，如 linux / windows / macos） */
  os?: string;
}

/**
 * 已配对 Agent 设备状态与指标查询能力。
 */
declare const agents: {
  /** 列出所有已配对设备（默认执行设备优先，支持按在线状态、标签、操作系统过滤） */
  list(filter?: WorkflowAgentFilter): WorkflowAgentInfo[];
  /** 列出当前在线的设备 */
  online(): WorkflowAgentInfo[];
  /** 获取当前配置的默认执行设备；未配置时返回 null */
  default(): WorkflowAgentInfo | null;
  /** 按 agentId 获取单个设备的实时状态与系统指标；未传入 agentId 时自动回退至默认执行设备；不存在返回 null */
  get(agentId?: string): WorkflowAgentInfo | null;
};
