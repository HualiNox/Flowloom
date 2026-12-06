/** 本次执行的触发事件负载 */
interface FlowloomExecutionEvent {
  readonly eventType: string;
  readonly payload: Record<string, unknown>;
  readonly emittedAt: string;
  readonly sourceTaskId?: string | null;
  readonly sourceRunId?: string | null;
}

/** 当前任务执行上下文元数据（由 Flowloom Core 注入并随执行下发至 Agent） */
declare const execution: {
  readonly runId: string;
  readonly taskId: string;
  readonly workflowName?: string;
  readonly runNumber: number;
  readonly message: string | null;
  readonly agentId: string | null;
  readonly agentHostname?: string | null;
  readonly agentTags: readonly string[];
  readonly triggerSource: 'MANUAL' | 'SCHEDULE' | 'EVENT' | 'TASK_CALL';
  readonly chainDepth: number;
  readonly event: FlowloomExecutionEvent | null;
};

/** 环境变量读取辅助方法 */
interface WorkflowEnvMethods {
  get(key: string): string | null;
  get(key: string, defaultValue: string): string;
  has(key: string): boolean;
  all(): Record<string, string>;
}

/** 由控制台根据当前工作流上下文动态注入的全局与工作流级常规变量声明 */
interface WorkflowCustomEnv {}

/**
 * 用户配置环境变量只读对象（按「全局 < 工作流级 < 单次运行覆盖」合并）。
 * 同时支持属性直接访问（如 `env.DEPLOY_ENV`）与辅助方法读取，并在 `shell.exec` / `shell.run` 中自动注入子进程环境。
 */
type WorkflowEnv = WorkflowEnvMethods &
  WorkflowCustomEnv &
  Readonly<Record<string, string | undefined>>;

declare const env: WorkflowEnv;

/** Flowloom 运行时自动注入的内置变量 */
interface WorkflowRuntimeEnvBuiltins {
  /** 当前运行的唯一 ID */
  readonly FLOWLOOM_RUN_ID: string;
  /** 当前工作流 ID */
  readonly FLOWLOOM_TASK_ID: string;
  /** 当前工作流名称 */
  readonly FLOWLOOM_WORKFLOW_NAME: string;
  /** 当前工作流递增构建序号（字符串） */
  readonly FLOWLOOM_RUN_NUMBER: string;
  /** 执行本次构建的目标 Agent ID */
  readonly FLOWLOOM_AGENT_ID: string;
  /** 执行本次构建的目标 Agent 主机名（若已上报） */
  readonly FLOWLOOM_AGENT_HOSTNAME?: string;
  /** 目标设备标签队列（逗号分隔） */
  readonly FLOWLOOM_AGENT_TAGS: string;
  /** 触发来源（MANUAL / SCHEDULE / EVENT / TASK_CALL） */
  readonly FLOWLOOM_TRIGGER_SOURCE: string;
  /** 事件级联深度（字符串） */
  readonly FLOWLOOM_CHAIN_DEPTH: string;
  /** 本次构建备注（若触发时提供） */
  readonly FLOWLOOM_BUILD_MESSAGE?: string;
  /** 触发事件类型（仅 EVENT 触发时提供） */
  readonly FLOWLOOM_EVENT_TYPE?: string;
}

/**
 * 运行时内置环境变量只读对象（与用户配置 `env` 隔离，互不冲突）。
 * 支持直接读取 `runtimeEnv.FLOWLOOM_RUN_ID` 或 `runtimeEnv.get('FLOWLOOM_RUN_ID')`。
 */
type WorkflowRuntimeEnv = WorkflowEnvMethods &
  WorkflowRuntimeEnvBuiltins &
  Readonly<Record<string, string | undefined>>;

declare const runtimeEnv: WorkflowRuntimeEnv;

/**
 * 向 Flowloom Core 事件总线发布事件，异步触发订阅该事件的启用任务。
 * @returns 本次成功派发的下游运行数量
 */
declare function emitEvent(
  eventType: string,
  payload?: Record<string, unknown>,
): number;

/**
 * 异步触发另一个已注册任务并传入临时覆盖绑定。
 * @returns 目标运行的 runId；若因并发策略跳过则返回 null
 */
declare function triggerTask(
  taskId: string,
  bindings?: Record<string, unknown>,
): string | null;

/** 沙箱日志采集器（受单次日志条数与长度上限约束） */
interface WorkflowLogger {
  debug(...args: unknown[]): void;
  log(...args: unknown[]): void;
  info(...args: unknown[]): void;
  warn(...args: unknown[]): void;
  error(...args: unknown[]): void;
}

declare const console: WorkflowLogger;
