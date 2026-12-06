/**
 * Flowloom Monaco TypeScript 编辑器运行时初始化、沙箱宿主类型定义与 ES6 产物编译工具。
 */

import * as monaco from 'monaco-editor';
import EditorWorker from 'monaco-editor/editor/editor.worker.js?worker';
import TsWorker from 'monaco-editor/language/typescript/ts.worker.js?worker';

export interface ScriptDiagnosticItem {
  severity: 'error' | 'warning';
  message: string;
  line: number;
  column: number;
}

const FLOWLOOM_GLOBAL_DTS = `
/** 本次执行的触发事件负载 */
interface FlowloomExecutionEvent {
  readonly eventType: string;
  readonly payload: Record<string, unknown>;
  readonly emittedAt: string;
  readonly sourceTaskId?: string | null;
  readonly sourceRunId?: string | null;
}

/** 当前任务执行上下文元数据（由 Flowloom Core 只读注入） */
declare const execution: {
  readonly runId: string;
  readonly taskId: string;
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
  /** 固定间隔触发（单位：毫秒） */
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
`;

let initialized = false;

export function ensureMonacoSetup(): void {
  if (initialized) {
    return;
  }
  initialized = true;

  const globalScope = globalThis as unknown as {
    MonacoEnvironment?: {
      getWorker: (_workerId: string, label: string) => Worker;
    };
  };

  if (!globalScope.MonacoEnvironment) {
    globalScope.MonacoEnvironment = {
      getWorker(_workerId: string, label: string): Worker {
        if (label === 'typescript' || label === 'javascript') {
          return new TsWorker();
        }
        return new EditorWorker();
      },
    };
  }

  monaco.typescript.typescriptDefaults.setCompilerOptions({
    target: monaco.typescript.ScriptTarget.ES2015,
    module: monaco.typescript.ModuleKind.None,
    // 仅加载纯 ES2015 标准库，排除 lib.dom.d.ts（避免 status/name 等全局冲突及浏览器 API 误提示）
    lib: ['lib.es2015.d.ts'],
    allowNonTsExtensions: true,
    strict: true,
    noEmitOnError: false,
    removeComments: false,
    noLib: false,
  });

  monaco.typescript.typescriptDefaults.setDiagnosticsOptions({
    noSemanticValidation: false,
    noSyntaxValidation: false,
    // 允许顶层直接出现脚本最后一个表达式作为返回值
    diagnosticCodesToIgnore: [1375, 1378],
  });

  monaco.typescript.typescriptDefaults.setExtraLibs([
    {
      content: FLOWLOOM_GLOBAL_DTS,
      filePath: 'file:///flowloom-runtime.d.ts',
    },
  ]);

  monaco.editor.defineTheme('flowloom-light', {
    base: 'vs',
    inherit: true,
    rules: [
      {token: 'comment', foreground: '71717a', fontStyle: 'italic'},
      {token: 'keyword', foreground: '09090b', fontStyle: 'bold'},
      {token: 'string', foreground: '3f3f46'},
      {token: 'number', foreground: '18181b'},
    ],
    colors: {
      'editor.background': '#ffffff',
      'editor.foreground': '#09090b',
      'editorLineNumber.foreground': '#a1a1aa',
      'editorLineNumber.activeForeground': '#09090b',
      'editor.lineHighlightBackground': '#f4f4f5',
      'editor.selectionBackground': '#e4e4e7',
      'editorCursor.foreground': '#09090b',
      'editorIndentGuide.background1': '#e4e4e7',
    },
  });

  monaco.editor.defineTheme('flowloom-dark', {
    base: 'vs-dark',
    inherit: true,
    rules: [
      {token: 'comment', foreground: '71717a', fontStyle: 'italic'},
      {token: 'keyword', foreground: 'fafafa', fontStyle: 'bold'},
      {token: 'string', foreground: 'd4d4d8'},
      {token: 'number', foreground: 'e4e4e7'},
    ],
    colors: {
      'editor.background': '#0e0e11',
      'editor.foreground': '#fafafa',
      'editorLineNumber.foreground': '#52525b',
      'editorLineNumber.activeForeground': '#fafafa',
      'editor.lineHighlightBackground': '#1c1c21',
      'editor.selectionBackground': '#27272a',
      'editorCursor.foreground': '#fafafa',
      'editorIndentGuide.background1': '#27272a',
    },
  });
}

function flattenDiagnosticMessage(
  msg: string | {messageText: string; next?: Array<{messageText: string}>},
): string {
  if (typeof msg === 'string') {
    return msg;
  }
  const parts = [msg.messageText];
  if (Array.isArray(msg.next)) {
    for (const child of msg.next) {
      parts.push(child.messageText);
    }
  }
  return parts.join(' ');
}

export async function transpileTypeScriptModel(
  model: monaco.editor.ITextModel,
): Promise<{
  js: string;
  diagnostics: ScriptDiagnosticItem[];
}> {
  const getWorker = await monaco.typescript.getTypeScriptWorker();
  const client = await getWorker(model.uri);
  const fileName = model.uri.toString();

  const [syntactic, semantic, emit] = await Promise.all([
    client.getSyntacticDiagnostics(fileName),
    client.getSemanticDiagnostics(fileName),
    client.getEmitOutput(fileName),
  ]);

  const diagnostics: ScriptDiagnosticItem[] = [...syntactic, ...semantic].map(
    (diag) => {
      const pos = model.getPositionAt(diag.start ?? 0);
      return {
        severity: diag.category === 1 ? 'error' : 'warning',
        message: flattenDiagnosticMessage(diag.messageText),
        line: pos.lineNumber,
        column: pos.column,
      };
    },
  );

  const jsFile = emit.outputFiles.find((file) => file.name.endsWith('.js'));
  return {
    js: jsFile ? jsFile.text : model.getValue(),
    diagnostics,
  };
}
