/**
 * Flowloom Monaco TypeScript 编辑器运行时初始化、沙箱宿主类型定义与 ES6 产物编译工具。
 */

import * as monaco from 'monaco-editor';
import EditorWorker from 'monaco-editor/editor/editor.worker.js?worker';
import TsWorker from 'monaco-editor/language/typescript/ts.worker.js?worker';
import {
  BUILTIN_RUNTIME_ENV_VARS,
  buildWorkflowContextDts,
  formatEnvValuePreview,
  type WorkflowBuiltinEnvDescriptor,
  type WorkflowEditorTaskEntry,
  type WorkflowEditorVariableEntry,
} from '@/utils/workflowContextDts';
import {parseWorkflowOutlineFromSource} from '@/utils/workflowTemplates';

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

export interface WorkflowEditorContextPayload {
  variables?: WorkflowEditorVariableEntry[];
  workflows?: WorkflowEditorTaskEntry[];
}

const CONTEXT_ENV_LIB_PATH = 'file:///flowloom-context-env.d.ts';

let appliedDtsVersion: string | null = null;
let baseRuntimeLibs: RuntimeDtsLib[] = [];
let contextExtraLib: RuntimeDtsLib | null = null;

const editorContext: {
  variables: WorkflowEditorVariableEntry[];
  workflows: WorkflowEditorTaskEntry[];
} = {
  variables: [],
  workflows: [],
};

function syncExtraLibs(): void {
  const libs: RuntimeDtsLib[] = [...baseRuntimeLibs];
  if (contextExtraLib) {
    libs.push(contextExtraLib);
  }
  monaco.typescript.typescriptDefaults.setExtraLibs(
    libs.map((lib) => ({content: lib.content, filePath: lib.filePath})),
  );
}

/**
 * 应用 Core 服务端下发的运行时 .d.ts 声明；相同 version 重复调用将被忽略。
 */
export function applyRuntimeDts(version: string, libs: RuntimeDtsLib[]): void {
  ensureMonacoSetup();
  if (appliedDtsVersion === version) {
    return;
  }
  appliedDtsVersion = version;
  baseRuntimeLibs = [...libs];
  syncExtraLibs();
}

/**
 * 动态刷新当前工作流编辑器的上下文声明与补全/悬停元数据（环境变量列表、可触发工作流列表）。
 */
export function updateWorkflowEditorContext(
  payload: WorkflowEditorContextPayload,
): void {
  ensureMonacoSetup();

  if (payload.variables !== undefined) {
    editorContext.variables = [...payload.variables];
    const nextContent = buildWorkflowContextDts(editorContext.variables);
    if (contextExtraLib?.content !== nextContent) {
      contextExtraLib = {
        filePath: CONTEXT_ENV_LIB_PATH,
        content: nextContent,
      };
      syncExtraLibs();
    }
  }

  if (payload.workflows !== undefined) {
    editorContext.workflows = [...payload.workflows];
  }
}

function isWorkflowEditorModel(model: monaco.editor.ITextModel): boolean {
  return model.uri.path.startsWith('/workflows/');
}

function formatVariableDocs(item: WorkflowEditorVariableEntry): string {
  const scopeLabel = item.scope === 'WORKFLOW' ? '工作流变量' : '全局环境变量';
  const overrideNote = item.overridden ? '（覆盖全局变量）' : '';
  const parts: string[] = [`**[${scopeLabel}]**${overrideNote}`];
  if (item.description?.trim()) {
    parts.push(item.description.trim());
  }
  parts.push(`当前值: \`${formatEnvValuePreview(item.value)}\``);
  return parts.join('\n\n');
}

function formatBuiltinEnvDocs(item: WorkflowBuiltinEnvDescriptor): string {
  const tag = item.optional
    ? '**[runtimeEnv · 可选]**'
    : '**[runtimeEnv · 内置]**';
  return `${tag}\n\n${item.description}`;
}

function extractQuotedItems(slice: string): Set<string> {
  const seen = new Set<string>();
  const regex = /(['"])([^'"]+)\1/g;
  let match: RegExpExecArray | null = regex.exec(slice);
  while (match !== null) {
    const val = match[2]?.trim();
    if (val) {
      seen.add(val);
    }
    match = regex.exec(slice);
  }
  return seen;
}

function findMatchedStringArgAtColumn(
  lineText: string,
  colIndex: number,
  pattern: RegExp,
): {key: string; startCol: number; endCol: number} | null {
  const flags = pattern.flags.includes('g')
    ? pattern.flags
    : `${pattern.flags}g`;
  const globalRegex = new RegExp(pattern.source, flags);
  let match: RegExpExecArray | null = globalRegex.exec(lineText);
  while (match !== null) {
    const key = match[2];
    if (key) {
      const fullStart = match.index;
      const fullEnd = fullStart + match[0].length;
      if (colIndex >= fullStart && colIndex <= fullEnd) {
        const keyOffsetInMatch = match[0].lastIndexOf(key);
        const startCol = fullStart + keyOffsetInMatch + 1;
        const endCol = startCol + key.length;
        return {key, startCol, endCol};
      }
    }
    match = globalRegex.exec(lineText);
  }
  return null;
}

function registerWorkflowLanguageProviders(): void {
  monaco.languages.registerCompletionItemProvider('typescript', {
    triggerCharacters: ["'", '"'],
    provideCompletionItems(model, position) {
      if (!isWorkflowEditorModel(model)) {
        return undefined;
      }

      const linePrefix = model
        .getLineContent(position.lineNumber)
        .slice(0, position.column - 1);

      // 1. env.get('...') / env.has('...') / ctx.env.get('...') / ctx.env.has('...')
      const envMatch =
        /(?:^|[^\w$])(?:ctx\.)?env\.(?:get|has)\(\s*(['"])([^'"]*)$/.exec(
          linePrefix,
        );
      if (envMatch) {
        const typed = envMatch[2] ?? '';
        const range: monaco.IRange = {
          startLineNumber: position.lineNumber,
          startColumn: position.column - typed.length,
          endLineNumber: position.lineNumber,
          endColumn: position.column,
        };
        const deduped = new Map<string, WorkflowEditorVariableEntry>();
        for (const item of editorContext.variables) {
          deduped.set(item.name, item);
        }
        return {
          suggestions: Array.from(deduped.values()).map((item) => ({
            label: item.name,
            kind: monaco.languages.CompletionItemKind.Variable,
            detail:
              item.scope === 'WORKFLOW'
                ? item.overridden
                  ? 'Workflow (覆盖全局)'
                  : 'Workflow'
                : 'Global',
            documentation: {
              value: formatVariableDocs(item),
            },
            insertText: item.name,
            sortText: `${item.scope === 'WORKFLOW' ? '0' : '1'}_${item.name}`,
            range,
          })),
        };
      }

      // 2. runtimeEnv.get('...') / runtimeEnv.has('...') / ctx.runtimeEnv.get|has('...')
      const runtimeEnvMatch =
        /(?:^|[^\w$])(?:ctx\.)?runtimeEnv\.(?:get|has)\(\s*(['"])([^'"]*)$/.exec(
          linePrefix,
        );
      if (runtimeEnvMatch) {
        const typed = runtimeEnvMatch[2] ?? '';
        const range: monaco.IRange = {
          startLineNumber: position.lineNumber,
          startColumn: position.column - typed.length,
          endLineNumber: position.lineNumber,
          endColumn: position.column,
        };
        return {
          suggestions: BUILTIN_RUNTIME_ENV_VARS.map((item) => ({
            label: item.name,
            kind: monaco.languages.CompletionItemKind.Constant,
            detail: item.optional ? 'runtimeEnv (可选)' : 'runtimeEnv (内置)',
            documentation: {
              value: formatBuiltinEnvDocs(item),
            },
            insertText: item.name,
            range,
          })),
        };
      }

      // 3. triggerTask('...') / ctx.triggerTask('...')
      const triggerMatch =
        /(?:^|[^\w$])(?:ctx\.)?triggerTask\(\s*(['"])([^'"]*)$/.exec(
          linePrefix,
        );
      if (triggerMatch) {
        const typed = triggerMatch[2] ?? '';
        const range: monaco.IRange = {
          startLineNumber: position.lineNumber,
          startColumn: position.column - typed.length,
          endLineNumber: position.lineNumber,
          endColumn: position.column,
        };
        return {
          suggestions: editorContext.workflows.map((wf) => ({
            label: wf.id,
            kind: monaco.languages.CompletionItemKind.Value,
            detail: wf.triggerType ? `${wf.name} · ${wf.triggerType}` : wf.name,
            documentation: {
              value: `工作流名称: **${wf.name}** (\`${wf.id}\`)`,
            },
            insertText: wf.id,
            range,
          })),
        };
      }

      // 4. dependsOn: ['...']（支持多行数组依赖）
      const startLine = Math.max(1, position.lineNumber - 25);
      const multiLinePrefix = model.getValueInRange({
        startLineNumber: startLine,
        startColumn: 1,
        endLineNumber: position.lineNumber,
        endColumn: position.column,
      });
      const dependsOnMatch =
        /\bdependsOn\s*:\s*\[((?:[^[\]]*?,\s*)?)(['"])([^'"]*)$/.exec(
          multiLinePrefix,
        );
      if (dependsOnMatch) {
        const beforeItems = dependsOnMatch[1] ?? '';
        const typed = dependsOnMatch[3] ?? '';
        const alreadySelected = extractQuotedItems(beforeItems);
        const outline = parseWorkflowOutlineFromSource(model.getValue());
        const range: monaco.IRange = {
          startLineNumber: position.lineNumber,
          startColumn: position.column - typed.length,
          endLineNumber: position.lineNumber,
          endColumn: position.column,
        };
        const candidateSteps = outline.steps.filter(
          (s) => !alreadySelected.has(s.name),
        );
        return {
          suggestions: candidateSteps.map((stepItem, idx) => ({
            label: stepItem.name,
            kind: monaco.languages.CompletionItemKind.EnumMember,
            detail:
              stepItem.dependsOn.length > 0
                ? `step · 依赖 ${stepItem.dependsOn.join(', ')}`
                : 'step',
            insertText: stepItem.name,
            sortText: String(idx).padStart(4, '0'),
            range,
          })),
        };
      }

      return undefined;
    },
  });

  monaco.languages.registerHoverProvider('typescript', {
    provideHover(model, position) {
      if (!isWorkflowEditorModel(model)) {
        return null;
      }

      const lineText = model.getLineContent(position.lineNumber);
      const colIndex = position.column - 1;

      const envArg = findMatchedStringArgAtColumn(
        lineText,
        colIndex,
        /(?:ctx\.)?env\.(?:get|has)\(\s*(['"])([^'"]+)\1/g,
      );
      if (envArg) {
        const found = editorContext.variables.find(
          (item) => item.name === envArg.key,
        );
        if (found) {
          return {
            range: new monaco.Range(
              position.lineNumber,
              envArg.startCol,
              position.lineNumber,
              envArg.endCol,
            ),
            contents: [{value: formatVariableDocs(found)}],
          };
        }
      }

      const runtimeArg = findMatchedStringArgAtColumn(
        lineText,
        colIndex,
        /(?:ctx\.)?runtimeEnv\.(?:get|has)\(\s*(['"])([^'"]+)\1/g,
      );
      if (runtimeArg) {
        const found = BUILTIN_RUNTIME_ENV_VARS.find(
          (item) => item.name === runtimeArg.key,
        );
        if (found) {
          return {
            range: new monaco.Range(
              position.lineNumber,
              runtimeArg.startCol,
              position.lineNumber,
              runtimeArg.endCol,
            ),
            contents: [{value: formatBuiltinEnvDocs(found)}],
          };
        }
      }

      const triggerArg = findMatchedStringArgAtColumn(
        lineText,
        colIndex,
        /(?:ctx\.)?triggerTask\(\s*(['"])([^'"]+)\1/g,
      );
      if (triggerArg) {
        const wf = editorContext.workflows.find(
          (item) => item.id === triggerArg.key,
        );
        if (wf) {
          return {
            range: new monaco.Range(
              position.lineNumber,
              triggerArg.startCol,
              position.lineNumber,
              triggerArg.endCol,
            ),
            contents: [
              {
                value: `**工作流: ${wf.name}** (\`${wf.id}\`)${wf.triggerType ? `\n\n触发类型: \`${wf.triggerType}\`` : ''}`,
              },
            ],
          };
        }
      }

      return null;
    },
  });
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

  registerWorkflowLanguageProviders();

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
      'editorSuggestWidget.foreground': '#1f2328',
      'editorSuggestWidget.selectedBackground': '#e6f2f0',
      'editorSuggestWidget.selectedForeground': '#111414',
      'editorSuggestWidget.selectedIconForeground': '#0f766e',
      'editorSuggestWidget.highlightForeground': '#0f766e',
      'editorSuggestWidget.focusHighlightForeground': '#115e59',
      'editorSuggestWidget.focusOutline': '#0f766e38',
      'editorSuggestWidgetStatus.foreground': '#646e6e',
      'list.hoverBackground': '#f1f3f2',
      'list.hoverForeground': '#111414',
      'editorHoverWidget.background': '#ffffff',
      'editorHoverWidget.border': '#d7dfdc',
      'editorHoverWidget.foreground': '#1f2328',
      'editorHoverWidget.statusBarBackground': '#f1f3f2',
      'editorHoverWidget.highlightForeground': '#0f766e',
      'widget.shadow': '#1118181a',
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
      'editorSuggestWidget.foreground': '#e6edf3',
      'editorSuggestWidget.selectedBackground': '#1b3130',
      'editorSuggestWidget.selectedForeground': '#f3f5f4',
      'editorSuggestWidget.selectedIconForeground': '#2dd4bf',
      'editorSuggestWidget.highlightForeground': '#2dd4bf',
      'editorSuggestWidget.focusHighlightForeground': '#5eead4',
      'editorSuggestWidget.focusOutline': '#2dd4bf40',
      'editorSuggestWidgetStatus.foreground': '#8a9594',
      'list.hoverBackground': '#1f2427',
      'list.hoverForeground': '#f3f5f4',
      'editorHoverWidget.background': '#15181a',
      'editorHoverWidget.border': '#2b3236',
      'editorHoverWidget.foreground': '#e6edf3',
      'editorHoverWidget.statusBarBackground': '#1b2022',
      'editorHoverWidget.highlightForeground': '#2dd4bf',
      'widget.shadow': '#00000080',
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
