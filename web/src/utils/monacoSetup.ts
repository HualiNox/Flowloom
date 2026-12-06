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
declare const console: {
  debug(...args: unknown[]): void;
  log(...args: unknown[]): void;
  info(...args: unknown[]): void;
  warn(...args: unknown[]): void;
  error(...args: unknown[]): void;
};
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
