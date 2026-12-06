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

  // 高可读性浅色代码主题（与 GitHub Light 画布与边框精准对齐）
  monaco.editor.defineTheme('flowloom-light', {
    base: 'vs',
    inherit: true,
    rules: [
      {token: 'comment', foreground: '6e7781', fontStyle: 'italic'},
      {token: 'comment.doc', foreground: '6e7781', fontStyle: 'italic'},
      {token: 'keyword', foreground: 'cf222e', fontStyle: 'bold'},
      {token: 'keyword.flow', foreground: 'cf222e', fontStyle: 'bold'},
      {token: 'type', foreground: '0550ae'},
      {token: 'type.identifier', foreground: '0550ae'},
      {token: 'string', foreground: '116329'},
      {token: 'string.escape', foreground: '9a6700'},
      {token: 'string.invalid', foreground: 'cf222e'},
      {token: 'number', foreground: '0550ae'},
      {token: 'number.hex', foreground: '0550ae'},
      {token: 'number.float', foreground: '0550ae'},
      {token: 'regexp', foreground: '116329'},
      {token: 'delimiter', foreground: '59636e'},
      {token: 'operator', foreground: '1f2328'},
      {token: 'identifier', foreground: '1f2328'},
      // TypeScript 语义高亮 Token
      {token: 'function', foreground: '8250df'},
      {token: 'method', foreground: '8250df'},
      {token: 'class', foreground: '953800'},
      {token: 'interface', foreground: '0550ae'},
      {token: 'enum', foreground: '953800'},
      {token: 'typeParameter', foreground: '0550ae'},
      {token: 'property', foreground: '0550ae'},
      {token: 'parameter', foreground: '953800'},
      {token: 'variable.readonly', foreground: '0550ae'},
      {token: 'namespace', foreground: '0550ae'},
    ],
    colors: {
      'editor.background': '#ffffff',
      'editor.foreground': '#1f2328',
      'editorLineNumber.foreground': '#8c959f',
      'editorLineNumber.activeForeground': '#1f2328',
      'editor.lineHighlightBackground': '#f1f3f2',
      'editor.selectionBackground': '#ddf4ff',
      'editor.inactiveSelectionBackground': '#eaeef2',
      'editor.wordHighlightBackground': '#ddf4ffaa',
      'editor.wordHighlightStrongBackground': '#b6e3ffaa',
      'editorBracketMatch.background': '#ddf4ffaa',
      'editorBracketMatch.border': '#54aeff',
      'editorBracketHighlight.foreground1': '#0f766e',
      'editorBracketHighlight.foreground2': '#1a7f37',
      'editorBracketHighlight.foreground3': '#9a6700',
      'editorCursor.foreground': '#1f2328',
      'editorIndentGuide.background1': '#e1e5e3',
      'editorIndentGuide.activeBackground1': '#8c959f',
      'editorSuggestWidget.background': '#ffffff',
      'editorSuggestWidget.border': '#d7dfdc',
      'editorSuggestWidget.selectedBackground': '#f3f4f6',
      'editorHoverWidget.background': '#ffffff',
      'editorHoverWidget.border': '#d7dfdc',
    },
  });

  // 高可读性暗色代码主题（与 GitHub Dark Default #0d1117 画布精准对齐）
  monaco.editor.defineTheme('flowloom-dark', {
    base: 'vs-dark',
    inherit: true,
    rules: [
      {token: 'comment', foreground: '8b949e', fontStyle: 'italic'},
      {token: 'comment.doc', foreground: '8b949e', fontStyle: 'italic'},
      {token: 'keyword', foreground: 'ff7b72', fontStyle: 'bold'},
      {token: 'keyword.flow', foreground: 'ff7b72', fontStyle: 'bold'},
      {token: 'type', foreground: '79c0ff'},
      {token: 'type.identifier', foreground: '79c0ff'},
      {token: 'string', foreground: 'a5d6ff'},
      {token: 'string.escape', foreground: '7ee787'},
      {token: 'string.invalid', foreground: 'f85149'},
      {token: 'number', foreground: '79c0ff'},
      {token: 'number.hex', foreground: '79c0ff'},
      {token: 'number.float', foreground: '79c0ff'},
      {token: 'regexp', foreground: '7ee787'},
      {token: 'delimiter', foreground: '8b949e'},
      {token: 'operator', foreground: 'e6edf3'},
      {token: 'identifier', foreground: 'e6edf3'},
      // TypeScript 语义高亮 Token
      {token: 'function', foreground: 'd2a8ff'},
      {token: 'method', foreground: 'd2a8ff'},
      {token: 'class', foreground: 'ffa657'},
      {token: 'interface', foreground: '79c0ff'},
      {token: 'enum', foreground: 'ffa657'},
      {token: 'typeParameter', foreground: '79c0ff'},
      {token: 'property', foreground: '79c0ff'},
      {token: 'parameter', foreground: 'ffa657'},
      {token: 'variable.readonly', foreground: '79c0ff'},
      {token: 'namespace', foreground: '79c0ff'},
    ],
    colors: {
      'editor.background': '#0d1011',
      'editor.foreground': '#e6edf3',
      'editorLineNumber.foreground': '#6e7681',
      'editorLineNumber.activeForeground': '#e6edf3',
      'editor.lineHighlightBackground': '#171c1e',
      'editor.selectionBackground': '#264f7888',
      'editor.inactiveSelectionBackground': '#21262daa',
      'editor.wordHighlightBackground': '#388bfd33',
      'editor.wordHighlightStrongBackground': '#388bfd55',
      'editorBracketMatch.background': '#388bfd33',
      'editorBracketMatch.border': '#58a6ff88',
      'editorBracketHighlight.foreground1': '#79c0ff',
      'editorBracketHighlight.foreground2': '#56d364',
      'editorBracketHighlight.foreground3': '#e3b341',
      'editorCursor.foreground': '#e6edf3',
      'editorIndentGuide.background1': '#252b2e',
      'editorIndentGuide.activeBackground1': '#4c575c',
      'editorSuggestWidget.background': '#15181a',
      'editorSuggestWidget.border': '#2b3236',
      'editorSuggestWidget.selectedBackground': '#1f2629',
      'editorHoverWidget.background': '#15181a',
      'editorHoverWidget.border': '#2b3236',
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
