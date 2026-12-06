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
  readonly triggerSource: 'MANUAL' | 'SCHEDULE' | 'EVENT' | 'TASK_CALL';
  readonly chainDepth: number;
  readonly event: FlowloomExecutionEvent | null;
  readonly params: Record<string, unknown>;
  readonly steps: Readonly<Record<string, unknown>>;
  readonly log: WorkflowLogger;
  emit(eventType: string, payload?: Record<string, unknown>): number;
  triggerTask(
    taskId: string,
    bindings?: Record<string, unknown>,
  ): string | null;
}

/** 单个流水线步骤的可选控制配置 */
interface WorkflowStepOptions<TPrev = unknown> {
  /** 条件守卫：返回 false 时跳过该步骤 */
  when?: (ctx: WorkflowContext, prev: TPrev) => boolean;
  /** 若为 true，当前步骤抛错时记录 warn 日志并继续执行后续步骤 */
  continueOnError?: boolean;
}

/** 工作流步骤节点定义 */
interface WorkflowStepDefinition<TPrev = any, TOut = any> {
  readonly __flowloomStep: true;
  readonly name: string;
  readonly run: (ctx: WorkflowContext, prev: TPrev) => TOut;
  readonly when?: (ctx: WorkflowContext, prev: TPrev) => boolean;
  readonly continueOnError?: boolean;
}

/**
 * 声明一个工作流流水线步骤节点。
 * @param name 步骤名称（结果将自动存入 ctx.steps[name]）
 * @param handler 步骤处理函数，接收上下文 ctx 与上一步骤输出 prev
 */
declare function step<TPrev = any, TOut = unknown>(
  name: string,
  handler: (ctx: WorkflowContext, prev: TPrev) => TOut,
  options?: WorkflowStepOptions<TPrev>,
): WorkflowStepDefinition<TPrev, TOut>;

/** 声明式工作流定义配置对象（支持多步骤流水线或单入口 run） */
type WorkflowDefinitionSpec<TResult = unknown> =
  | {
      /** 可选固定任务 ID（新建保存时优先生效） */
      id?: string;
      /** 工作流名称（同步至任务名称） */
      name: string;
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
      /** 顺序编排步骤列表 */
      steps: ReadonlyArray<WorkflowStepDefinition<any, any>>;
      run?: never;
    }
  | {
      id?: string;
      name: string;
      trigger?: WorkflowTriggerSpec;
      overlap?: WorkflowOverlapPolicy;
      maxConcurrentRuns?: number;
      enabled?: boolean;
      timeoutMs?: number;
      maxInstructions?: number;
      bindings?: Record<string, unknown>;
      /** 单函数入口处理器 */
      run: (ctx: WorkflowContext) => TResult;
      steps?: never;
    };

/**
 * Flowloom 声明式工作流定义入口。
 * 在校验与部署阶段自动向 Core 同步工作流配置，在运行阶段编排并执行步骤或处理器。
 */
declare function defineWorkflow<TResult = unknown>(
  spec: WorkflowDefinitionSpec<TResult>,
): TResult;
