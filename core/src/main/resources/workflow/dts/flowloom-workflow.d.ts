/** 工作流并发重叠策略 */
type WorkflowOverlapPolicy = 'SKIP' | 'ALLOW_PARALLEL';

/** 工作流触发器声明规范 */
type WorkflowTriggerSpec =
  | { readonly type: 'MANUAL' }
  | {
      readonly type: 'INTERVAL';
      readonly everyMs: number;
      readonly initialDelayMs?: number;
    }
  | {
      readonly type: 'CRON';
      readonly cronExpression: string;
      readonly zoneId?: string | null;
    }
  | {
      readonly type: 'EVENT';
      readonly eventType: string;
    };

/** 工作流触发器构建原语 */
declare const trigger: {
  /** 手动触发（默认值） */
  manual(): WorkflowTriggerSpec;
  /** 固定间隔触发（单位：毫秒，不得低于 Core 配置的最小间隔） */
  interval(everyMs: number, initialDelayMs?: number): WorkflowTriggerSpec;
  /** 6 段 Spring Cron 定时触发（可选 IANA 时区） */
  cron(expression: string, zoneId?: string): WorkflowTriggerSpec;
  /** 事件总线触发 */
  event(eventType: string): WorkflowTriggerSpec;
};

/** 工作流单次执行运行时上下文 */
interface WorkflowContext {
  readonly runId: string;
  readonly taskId: string;
  /** 本次运行在当前工作流下的递增构建号（#1, #2...） */
  readonly runNumber: number;
  /** 本次运行的可选备注信息 */
  readonly message: string | null;
  /** 本次实际执行该工作流的 Agent 设备 ID */
  readonly agentId: string | null;
  /** 本次运行使用的 Agent 标签队列条件（按定向设备执行时为空数组） */
  readonly agentTags: readonly string[];
  readonly triggerSource: 'MANUAL' | 'SCHEDULE' | 'EVENT' | 'TASK_CALL';
  readonly chainDepth: number;
  readonly event: FlowloomExecutionEvent | null;
  readonly params: Record<string, unknown>;
  /** 生效的常规环境变量（支持 `ctx.env.FOO` 与 `ctx.env.get('FOO', 'default')`） */
  readonly env: WorkflowEnv;
  /** 运行时内置环境变量（支持 `ctx.runtimeEnv.FLOWLOOM_RUN_ID` 与 `ctx.runtimeEnv.get(...)`） */
  readonly runtimeEnv: WorkflowRuntimeEnv;
  readonly steps: Readonly<Record<string, unknown>>;
  readonly log: WorkflowLogger;
  emit(eventType: string, payload?: Record<string, unknown>): number;
  triggerTask(
    taskId: string,
    bindings?: Record<string, unknown>,
  ): string | null;
  /** 可取消的同步休眠（受单次运行总超时预算约束） */
  sleep(ms: number): void;
}

/** 步骤重试策略配置 */
interface WorkflowRetryOptions {
  /** 最大重试次数（不含首次执行，例如 2 表示最多执行 3 次） */
  times: number;
  /** 初始重试间隔（毫秒，默认 200） */
  delayMs?: number;
  /** 退避策略：fixed 固定间隔 / exponential 指数退避（默认 fixed） */
  backoff?: 'fixed' | 'exponential';
  /** 指数退避单次等待上限（毫秒，默认 10000） */
  maxDelayMs?: number;
}

/** 单个流水线步骤的可选控制配置 */
interface WorkflowStepOptions<TPrev = unknown> {
  /**
   * 显式声明当前步骤所依赖的上游步骤名称列表（启用 DAG 并行编排模式）：
   * - 一旦任意步骤声明了 `dependsOn`，工作流即进入 DAG 模式，无依赖冲突的步骤将在 Agent 上真正并行执行；
   * - 依赖为单一步骤时，`prev` 直接传入该上游步骤输出；依赖多个步骤时，`prev` 为 `{ [depName]: output }` 映射；
   * - 所有已完成上游步骤的输出均可通过 `ctx.steps[stepName]` 读取（并行步骤间共享独立作用域，依赖 JSON 序列化传递）。
   */
  dependsOn?: readonly string[];
  /** 条件守卫：返回 false 时跳过该步骤 */
  when?: (ctx: WorkflowContext, prev: TPrev) => boolean | Promise<boolean>;
  /** 若为 true，当前步骤抛错时记录 warn 日志并继续执行后续步骤 */
  continueOnError?: boolean;
  /** 失败重试策略（可直接传重试次数或详细配置） */
  retry?: number | WorkflowRetryOptions;
  /** 单次尝试耗时上限（毫秒，超时后按失败处理并可触发 retry / onError） */
  timeoutMs?: number;
}

/** 工作流步骤节点定义 */
interface WorkflowStepDefinition<TPrev = any, TOut = any> {
  readonly __flowloomStep: true;
  readonly name: string;
  readonly run: (ctx: WorkflowContext, prev: TPrev) => TOut;
  readonly dependsOn?: readonly string[];
  readonly when?: (ctx: WorkflowContext, prev: TPrev) => boolean | Promise<boolean>;
  readonly continueOnError?: boolean;
  readonly retry?: WorkflowRetryOptions;
  readonly timeoutMs?: number;
}

/** 工作流失败错误上下文（传入 onError 钩子） */
interface WorkflowErrorContext {
  readonly message: string;
  readonly step: string | null;
  readonly attempts: number;
}

/**
 * 声明一个工作流流水线步骤节点。
 * @param name 步骤名称（结果将自动存入 ctx.steps[name]；DAG 模式下步骤名须唯一）
 * @param handler 步骤处理函数，接收上下文 ctx 与上游输出 prev
 * @param options 步骤控制项（支持 dependsOn 并行依赖、when 条件守卫、retry 重试与 timeoutMs 超时）
 */
declare function step<TPrev = any, TOut = unknown>(
  name: string,
  handler: (ctx: WorkflowContext, prev: TPrev) => TOut,
  options?: WorkflowStepOptions<TPrev>,
): WorkflowStepDefinition<TPrev, TOut>;

/** 声明式工作流定义配置对象（支持多步骤顺序/并行 DAG 流水线或单入口 run） */
type WorkflowDefinitionSpec<TResult = unknown> =
  | {
      /** 可选固定任务 ID（新建保存时优先生效） */
      id?: string;
      /** 工作流名称（同步至任务名称） */
      name: string;
      /** 可选指定执行目标设备 ID（优先于 agentTags；均未指定时使用默认执行设备） */
      agentId?: string | null;
      /** 可选目标设备标签队列条件（同时匹配全部标签，支持设备 tag 及系统隐式 os/arch 标签，最少负载自动选机） */
      agentTags?: readonly string[] | null;
      /** 触发器（默认 MANUAL） */
      trigger?: WorkflowTriggerSpec;
      /** 并发重叠策略 */
      overlap?: WorkflowOverlapPolicy;
      /** 最大并发实例数 */
      maxConcurrentRuns?: number;
      /** 是否启用自动触发 */
      enabled?: boolean;
      /** 单次执行超时限制（毫秒） */
      timeoutMs?: number;
      /** 单次最大指令预算 */
      maxInstructions?: number;
      /** 默认参数绑定（合入 ctx.params） */
      bindings?: Record<string, unknown>;
      /** 失败回调钩子（适合发送告警通知；执行完毕后本次运行仍标记为失败） */
      onError?: (error: WorkflowErrorContext, ctx: WorkflowContext) => unknown;
      /** 顺序或并行 DAG 编排步骤列表（任一步骤声明 dependsOn 即启用并行 DAG） */
      steps: ReadonlyArray<WorkflowStepDefinition<any, any>>;
      run?: never;
    }
  | {
      id?: string;
      name: string;
      /** 可选指定执行目标设备 ID（优先于 agentTags；均未指定时使用默认执行设备） */
      agentId?: string | null;
      /** 可选目标设备标签队列条件（同时匹配全部标签，支持设备 tag 及系统隐式 os/arch 标签，最少负载自动选机） */
      agentTags?: readonly string[] | null;
      trigger?: WorkflowTriggerSpec;
      overlap?: WorkflowOverlapPolicy;
      maxConcurrentRuns?: number;
      enabled?: boolean;
      timeoutMs?: number;
      maxInstructions?: number;
      bindings?: Record<string, unknown>;
      /** 失败回调钩子（适合发送告警通知；执行完毕后本次运行仍标记为失败） */
      onError?: (error: WorkflowErrorContext, ctx: WorkflowContext) => unknown;
      /** 单函数入口处理器 */
      run: (ctx: WorkflowContext) => TResult;
      steps?: never;
    };

/**
 * Flowloom 声明式工作流定义入口。
 * 在校验与部署阶段自动向 Core 同步工作流配置，在运行阶段下发至目标 Agent 执行。
 */
declare function defineWorkflow<TResult = unknown>(
  spec: WorkflowDefinitionSpec<TResult>,
): TResult;
