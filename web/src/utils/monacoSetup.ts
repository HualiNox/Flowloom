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

export interface RuntimeDtsLib {
  filePath: string;
  content: string;
}

let appliedDtsVersion: string | null = null;

/**
 * 应用 Core 服务端下发的运行时 .d.ts 声明；相同 version 重复调用将被忽略。
 */
export function applyRuntimeDts(version: string, libs: RuntimeDtsLib[]): void {
  ensureMonacoSetup();
  if (appliedDtsVersion === version) {
    return;
  }
  appliedDtsVersion = version;
  monaco.typescript.typescriptDefaults.setExtraLibs(
    libs.map((lib) => ({content: lib.content, filePath: lib.filePath})),
  );
}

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

  // 高可读性浅色代码主题（保持 Flowloom 干净画布，同时对语法与语义 Token 做清晰着色区分）
  monaco.editor.defineTheme('flowloom-light', {
    base: 'vs',
    inherit: true,
    rules: [
      {token: 'comment', foreground: '6b7280', fontStyle: 'italic'},
      {token: 'comment.doc', foreground: '6b7280', fontStyle: 'italic'},
      {token: 'keyword', foreground: 'cf222e', fontStyle: 'bold'},
      {token: 'keyword.flow', foreground: 'cf222e', fontStyle: 'bold'},
      {token: 'type', foreground: '0550ae'},
      {token: 'type.identifier', foreground: '0550ae'},
      {token: 'string', foreground: '116329'},
      {token: 'string.escape', foreground: 'b45309'},
      {token: 'string.invalid', foreground: 'dc2626'},
      {token: 'number', foreground: 'b45309'},
      {token: 'number.hex', foreground: 'b45309'},
      {token: 'number.float', foreground: 'b45309'},
      {token: 'regexp', foreground: '0f766e'},
      {token: 'delimiter', foreground: '52525b'},
      {token: 'operator', foreground: '3f3f46'},
      {token: 'identifier', foreground: '18181b'},
      // TypeScript 语义高亮 Token
      {token: 'function', foreground: '7c3aed'},
      {token: 'method', foreground: '7c3aed'},
      {token: 'class', foreground: '0550ae'},
      {token: 'interface', foreground: '0550ae'},
      {token: 'enum', foreground: '0550ae'},
      {token: 'typeParameter', foreground: '0369a1'},
      {token: 'property', foreground: '0f4c81'},
      {token: 'parameter', foreground: '9a3412'},
      {token: 'variable.readonly', foreground: '1d4ed8'},
      {token: 'namespace', foreground: '0550ae'},
    ],
    colors: {
      'editor.background': '#ffffff',
      'editor.foreground': '#18181b',
      'editorLineNumber.foreground': '#a1a1aa',
      'editorLineNumber.activeForeground': '#18181b',
      'editor.lineHighlightBackground': '#f4f4f5',
      'editor.selectionBackground': '#dbeafe',
      'editor.inactiveSelectionBackground': '#e4e4e7',
      'editor.wordHighlightBackground': '#e0f2fe99',
      'editor.wordHighlightStrongBackground': '#bfdbfeaa',
      'editorBracketMatch.background': '#dbeafe99',
      'editorBracketMatch.border': '#93c5fd',
      'editorBracketHighlight.foreground1': '#0550ae',
      'editorBracketHighlight.foreground2': '#7c3aed',
      'editorBracketHighlight.foreground3': '#0f766e',
      'editorCursor.foreground': '#18181b',
      'editorIndentGuide.background1': '#e4e4e7',
      'editorIndentGuide.activeBackground1': '#a1a1aa',
      'editorSuggestWidget.background': '#ffffff',
      'editorSuggestWidget.border': '#e4e4e7',
      'editorSuggestWidget.selectedBackground': '#f4f4f5',
      'editorHoverWidget.background': '#ffffff',
      'editorHoverWidget.border': '#e4e4e7',
    },
  });

  // 高可读性暗色代码主题（贴合 Flowloom 暗黑画布，高对比语义着色）
  monaco.editor.defineTheme('flowloom-dark', {
    base: 'vs-dark',
    inherit: true,
    rules: [
      {token: 'comment', foreground: '71717a', fontStyle: 'italic'},
      {token: 'comment.doc', foreground: '71717a', fontStyle: 'italic'},
      {token: 'keyword', foreground: 'ff7b72', fontStyle: 'bold'},
      {token: 'keyword.flow', foreground: 'ff7b72', fontStyle: 'bold'},
      {token: 'type', foreground: '79c0ff'},
      {token: 'type.identifier', foreground: '79c0ff'},
      {token: 'string', foreground: '7ee787'},
      {token: 'string.escape', foreground: 'ffa657'},
      {token: 'string.invalid', foreground: 'f87171'},
      {token: 'number', foreground: 'ffa657'},
      {token: 'number.hex', foreground: 'ffa657'},
      {token: 'number.float', foreground: 'ffa657'},
      {token: 'regexp', foreground: '5eead4'},
      {token: 'delimiter', foreground: 'a1a1aa'},
      {token: 'operator', foreground: 'd4d4d8'},
      {token: 'identifier', foreground: 'e4e4e7'},
      // TypeScript 语义高亮 Token
      {token: 'function', foreground: 'd2a8ff'},
      {token: 'method', foreground: 'd2a8ff'},
      {token: 'class', foreground: '79c0ff'},
      {token: 'interface', foreground: '79c0ff'},
      {token: 'enum', foreground: '79c0ff'},
      {token: 'typeParameter', foreground: '93c5fd'},
      {token: 'property', foreground: 'a5d6ff'},
      {token: 'parameter', foreground: 'fdba74'},
      {token: 'variable.readonly', foreground: '93c5fd'},
      {token: 'namespace', foreground: '79c0ff'},
    ],
    colors: {
      'editor.background': '#0e0e11',
      'editor.foreground': '#e4e4e7',
      'editorLineNumber.foreground': '#52525b',
      'editorLineNumber.activeForeground': '#e4e4e7',
      'editor.lineHighlightBackground': '#18181e',
      'editor.selectionBackground': '#2563eb4d',
      'editor.inactiveSelectionBackground': '#27272a99',
      'editor.wordHighlightBackground': '#3b82f633',
      'editor.wordHighlightStrongBackground': '#3b82f655',
      'editorBracketMatch.background': '#3b82f633',
      'editorBracketMatch.border': '#60a5fa88',
      'editorBracketHighlight.foreground1': '#79c0ff',
      'editorBracketHighlight.foreground2': '#d2a8ff',
      'editorBracketHighlight.foreground3': '#7ee787',
      'editorCursor.foreground': '#fafafa',
      'editorIndentGuide.background1': '#27272a',
      'editorIndentGuide.activeBackground1': '#52525b',
      'editorSuggestWidget.background': '#16161a',
      'editorSuggestWidget.border': '#27272a',
      'editorSuggestWidget.selectedBackground': '#27272a',
      'editorHoverWidget.background': '#16161a',
      'editorHoverWidget.border': '#27272a',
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
