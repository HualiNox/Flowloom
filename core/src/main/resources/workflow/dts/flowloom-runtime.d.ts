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
