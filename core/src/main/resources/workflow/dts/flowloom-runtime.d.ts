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
  readonly runNumber: number;
  readonly message: string | null;
  readonly agentId: string | null;
  readonly agentTags: readonly string[];
  readonly triggerSource: 'MANUAL' | 'SCHEDULE' | 'EVENT' | 'TASK_CALL';
  readonly chainDepth: number;
  readonly event: FlowloomExecutionEvent | null;
};

/**
 * 生效的普通环境变量只读对象（按「全局 < 工作流级 < 单次运行覆盖」合并）。
 * 同时支持属性直接访问（如 `env.DEPLOY_ENV`）与辅助方法读取，并在 `shell.exec` / `shell.run` 中自动注入子进程环境。
 */
interface WorkflowEnv extends Readonly<Record<string, string | undefined>> {
  get(key: string): string | null;
  get(key: string, defaultValue: string): string;
  has(key: string): boolean;
  all(): Record<string, string>;
}

declare const env: WorkflowEnv;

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
