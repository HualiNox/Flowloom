/**
 * 工作流脚本编辑器的上下文类型声明与内置运行时变量元数据生成工具。
 * 用于向 Monaco TypeScript Worker 动态注入 `WorkflowCustomEnv`（实现 `env.VAR` / `ctx.env.VAR` 智能补全与悬停文档），
 * 并为自定义 Completion / Hover Provider 提供统一的内置 `runtimeEnv` 描述清单。
 */

export interface WorkflowEditorVariableEntry {
  name: string;
  value: string;
  scope: 'GLOBAL' | 'WORKFLOW';
  overridden?: boolean;
  description?: string | null;
}

export interface WorkflowBuiltinEnvDescriptor {
  name: string;
  description: string;
  optional?: boolean;
}

export interface WorkflowEditorTaskEntry {
  id: string;
  name: string;
  triggerType?: string;
}

export const BUILTIN_RUNTIME_ENV_VARS: readonly WorkflowBuiltinEnvDescriptor[] = [
  {
    name: 'FLOWLOOM_RUN_ID',
    description: '当前运行的唯一 ID',
  },
  {
    name: 'FLOWLOOM_TASK_ID',
    description: '当前工作流 ID',
  },
  {
    name: 'FLOWLOOM_WORKFLOW_NAME',
    description: '当前工作流名称',
  },
  {
    name: 'FLOWLOOM_RUN_NUMBER',
    description: '当前工作流递增构建序号（字符串）',
  },
  {
    name: 'FLOWLOOM_AGENT_ID',
    description: '执行本次构建的目标 Agent ID',
  },
  {
    name: 'FLOWLOOM_AGENT_HOSTNAME',
    description: '执行本次构建的目标 Agent 主机名（若已上报）',
    optional: true,
  },
  {
    name: 'FLOWLOOM_AGENT_TAGS',
    description: '目标设备标签队列（逗号分隔）',
  },
  {
    name: 'FLOWLOOM_TRIGGER_SOURCE',
    description: '触发来源（MANUAL / SCHEDULE / EVENT / TASK_CALL）',
  },
  {
    name: 'FLOWLOOM_CHAIN_DEPTH',
    description: '事件级联深度（字符串）',
  },
  {
    name: 'FLOWLOOM_BUILD_MESSAGE',
    description: '本次构建备注（若触发时提供）',
    optional: true,
  },
  {
    name: 'FLOWLOOM_EVENT_TYPE',
    description: '触发事件类型（仅 EVENT 触发时提供）',
    optional: true,
  },
];

const IDENTIFIER_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*$/;
const RESERVED_ENV_KEYS = new Set(['get', 'has', 'all']);

export function escapeJsDocText(text: string): string {
  return text.replace(/\*\//g, '* /');
}

export function formatEnvValuePreview(value: string, maxLen = 80): string {
  if (value === '') {
    return '(空字符串)';
  }
  const singleLine = value.replace(/[\r\n\t]+/g, ' ').trim();
  const base = singleLine === '' ? '(空白字符)' : singleLine;
  if (base.length <= maxLen) {
    return base;
  }
  return `${base.slice(0, maxLen)}…`;
}

export function buildWorkflowContextDts(
  variables: readonly WorkflowEditorVariableEntry[],
): string {
  const deduped = new Map<string, WorkflowEditorVariableEntry>();
  for (const entry of variables) {
    const key = entry.name.trim();
    if (!IDENTIFIER_PATTERN.test(key) || RESERVED_ENV_KEYS.has(key)) {
      continue;
    }
    deduped.set(key, {...entry, name: key});
  }

  if (deduped.size === 0) {
    return '/** 由控制台根据当前工作流上下文动态注入的常规变量声明 */\ninterface WorkflowCustomEnv {}\n';
  }

  const lines: string[] = [
    '/** 由控制台根据当前工作流上下文动态注入的常规变量声明 */',
    'interface WorkflowCustomEnv {',
  ];

  for (const item of deduped.values()) {
    const scopeLabel = item.scope === 'WORKFLOW' ? '工作流变量' : '全局环境变量';
    const overrideNote = item.overridden ? '（覆盖全局变量）' : '';
    const desc = item.description?.trim();
    const preview = escapeJsDocText(formatEnvValuePreview(item.value));

    lines.push('  /**');
    lines.push(`   * [${scopeLabel}]${overrideNote}`);
    if (desc) {
      lines.push(`   * ${escapeJsDocText(desc)}`);
    }
    lines.push(`   * 当前值: \`${preview}\``);
    lines.push('   */');
    lines.push(`  readonly ${item.name}: string;`);
  }

  lines.push('}');
  lines.push('');
  return lines.join('\n');
}
