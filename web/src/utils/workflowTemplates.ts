/**
 * 工作流模板、触发器格式化与声明式 DSL 静态大纲解析工具。
 * 供工作流列表页、详情拓扑画布与代码编排页共享。
 */

import type {
  ExecutionStatus,
  WorkflowTriggerDto,
  WorkflowTriggerType,
} from '@/api/workflow/types';

export type WorkflowTemplateKey = 'basic' | 'polling' | 'event';

export interface WorkflowTemplatePreset {
  readonly key: WorkflowTemplateKey;
  readonly id: string;
  readonly name: string;
  readonly triggerType: WorkflowTriggerType;
  readonly everyMs?: string;
  readonly cronExpression?: string;
  readonly eventType?: string;
  readonly overlapPolicy: 'SKIP' | 'ALLOW_PARALLEL';
  readonly enabled: boolean;
  readonly steps: readonly string[];
  readonly code: string;
}

export interface ParsedStepOutline {
  readonly name: string;
  readonly hasRetry: boolean;
  readonly hasWhen: boolean;
  readonly hasTimeout: boolean;
  readonly continueOnError: boolean;
}

export interface ParsedWorkflowOutline {
  readonly steps: ParsedStepOutline[];
  readonly hasOnError: boolean;
  readonly isSingleRunMode: boolean;
}

export const BASIC_TEMPLATE = `// Flowloom 声明式工作流示例：在目标 Agent 上通过 shell.exec / shell.run 执行系统巡检
interface HostProbeResult {
  hostname: string;
  cwd: string;
  checkedAt: string;
}

defineWorkflow({
  name: 'Agent Shell Inspect',
  trigger: trigger.manual(),
  overlap: 'SKIP',
  onError(err, ctx) {
    ctx.log.error('Workflow failed on agent', ctx.agentId, err.step || '-', err.message);
  },
  steps: [
    step(
      'probe-host',
      (ctx): HostProbeResult => {
        const hostRes = shell.run('hostname', [], { timeoutMs: 5000 });
        const pwdRes = shell.exec('pwd || cd', { timeoutMs: 5000 });
        const hostname = hostRes.stdout.trim() || 'unknown';
        const cwd = pwdRes.stdout.trim() || '.';

        ctx.log.info('Executed on agent:', ctx.agentId, 'host:', hostname);
        return {
          hostname,
          cwd,
          checkedAt: new Date().toISOString(),
        };
      },
      { retry: { times: 2, delayMs: 300, backoff: 'exponential' }, timeoutMs: 10000 },
    ),
    step('summarize', (ctx, prev: HostProbeResult) => {
      const echoRes = shell.exec('echo "Flowloom agent ready on ' + prev.hostname + '"', {
        timeoutMs: 5000,
      });
      ctx.log.info('Shell output:', echoRes.stdout.trim());
      return {
        ...prev,
        message: echoRes.stdout.trim(),
        exitCode: echoRes.exitCode,
      };
    }),
  ],
});
`;

export const POLLING_TEMPLATE = `// 定时轮询 DSL 示例：在目标 Agent 上周期执行 Shell 探测，Core 自动比对 outputChanged
defineWorkflow({
  id: 'shell-poll',
  name: 'Shell Health Poll',
  trigger: trigger.interval(10000),
  overlap: 'SKIP',
  enabled: true,
  run(ctx) {
    const res = shell.exec('echo ok', { timeoutMs: 5000, throwOnError: false });
    ctx.log.info('Poll tick on agent', ctx.agentId, 'exit=' + res.exitCode);
    return {
      ok: res.ok,
      exitCode: res.exitCode,
      stdout: res.stdout.trim(),
    };
  },
});
`;

export const EVENT_TEMPLATE = `// 事件响应 DSL 示例：可通过事件总线或脚本 emitEvent(...) 发送 device.alert 事件触发并在 Agent 执行诊断命令
interface AlertInspection {
  triggered: boolean;
  severity: string;
  eventType?: string;
  payload?: Record<string, unknown>;
}

defineWorkflow({
  id: 'event-handler',
  name: 'Event Handler',
  trigger: trigger.event('device.alert'),
  overlap: 'ALLOW_PARALLEL',
  steps: [
    step('inspect', (ctx): AlertInspection => {
      if (!ctx.event) {
        ctx.log.warn('No event payload on manual run');
        return { triggered: false, severity: 'none' };
      }
      const level = String(ctx.event.payload.level || 'info');
      ctx.log.info('Received event:', ctx.event.eventType, JSON.stringify(ctx.event.payload));
      return {
        triggered: true,
        severity: level,
        eventType: ctx.event.eventType,
        payload: ctx.event.payload,
      };
    }),
    step(
      'diagnose',
      (ctx, prev: AlertInspection) => {
        const res = shell.run('hostname', [], { timeoutMs: 5000, throwOnError: false });
        ctx.log.warn('Diagnostic collected on agent:', ctx.agentId, res.stdout.trim());
        return {
          diagnosed: res.ok,
          host: res.stdout.trim(),
          eventType: prev.eventType,
          severity: prev.severity,
        };
      },
      { when: (_ctx, prev: AlertInspection) => prev.triggered && prev.severity === 'warn' },
    ),
  ],
});
`;

export const WORKFLOW_TEMPLATES: Record<
  WorkflowTemplateKey,
  WorkflowTemplatePreset
> = {
  basic: {
    key: 'basic',
    id: '',
    name: 'Agent Shell Inspect',
    triggerType: 'MANUAL',
    overlapPolicy: 'SKIP',
    enabled: true,
    steps: ['probe-host', 'summarize'],
    code: BASIC_TEMPLATE,
  },
  polling: {
    key: 'polling',
    id: 'shell-poll',
    name: 'Shell Health Poll',
    triggerType: 'INTERVAL',
    everyMs: '10000',
    overlapPolicy: 'SKIP',
    enabled: true,
    steps: [],
    code: POLLING_TEMPLATE,
  },
  event: {
    key: 'event',
    id: 'event-handler',
    name: 'Event Handler',
    triggerType: 'EVENT',
    eventType: 'device.alert',
    overlapPolicy: 'ALLOW_PARALLEL',
    enabled: true,
    steps: ['inspect', 'diagnose'],
    code: EVENT_TEMPLATE,
  },
};

export function formatTriggerLabel(
  trigger: WorkflowTriggerDto,
  manualLabel: string,
): string {
  switch (trigger.type) {
    case 'INTERVAL':
      return trigger.everyMs ? `Every ${trigger.everyMs}ms` : 'Interval';
    case 'CRON':
      return trigger.cronExpression || 'Cron';
    case 'EVENT':
      return trigger.eventType ? `Event: ${trigger.eventType}` : 'Event';
    default:
      return manualLabel;
  }
}

export function formatDurationCompact(ms?: number | null): string {
  if (ms === null || ms === undefined) {
    return '—';
  }
  if (ms < 1000) {
    return `${ms} ms`;
  }
  return `${(ms / 1000).toFixed(2)} s`;
}

export function formatRunTimestamp(iso?: string | null): string {
  if (!iso) {
    return '—';
  }
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return iso;
  }
  return d.toLocaleTimeString();
}

export function formatRunDateTime(iso?: string | null): string {
  if (!iso) {
    return '—';
  }
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return iso;
  }
  return d.toLocaleString();
}

export function getExecutionStatusTone(
  status?: ExecutionStatus | null,
): 'ok' | 'info' | 'error' | 'neutral' {
  switch (status) {
    case 'SUCCEEDED':
      return 'ok';
    case 'RUNNING':
    case 'PENDING':
      return 'info';
    case 'FAILED':
    case 'TIMEOUT':
      return 'error';
    default:
      return 'neutral';
  }
}

/**
 * 从 TypeScript DSL 源码轻量级解析步骤名与步骤配置项（retry / when / timeoutMs / continueOnError）及 onError 钩子，
 * 用于在未保存或未运行前实时驱动流程拓扑画布展示。
 */
export function parseWorkflowOutlineFromSource(
  source: string,
  fallbackSteps: readonly string[] = [],
): ParsedWorkflowOutline {
  const hasOnError = /\bonError\s*(?:\(|:)/.test(source);
  const stepRegex = /\bstep\s*\(\s*(['"`])([^'"`]+)\1/g;
  const matches: Array<{name: string; start: number}> = [];

  let match: RegExpExecArray | null = stepRegex.exec(source);
  while (match !== null) {
    const name = match[2]?.trim();
    if (name) {
      matches.push({name, start: match.index});
    }
    match = stepRegex.exec(source);
  }

  if (matches.length > 0) {
    const steps: ParsedStepOutline[] = matches.map((item, idx) => {
      const nextStart = matches[idx + 1]?.start ?? source.length;
      const slice = source.slice(item.start, nextStart);
      return {
        name: item.name,
        hasRetry: /\bretry\s*:/.test(slice),
        hasWhen: /\bwhen\s*(?::|\()/.test(slice),
        hasTimeout: /\btimeoutMs\s*:/.test(slice),
        continueOnError: /\bcontinueOnError\s*:\s*true\b/.test(slice),
      };
    });
    return {
      steps,
      hasOnError,
      isSingleRunMode: false,
    };
  }

  if (fallbackSteps.length > 0) {
    return {
      steps: fallbackSteps.map((name) => ({
        name,
        hasRetry: false,
        hasWhen: false,
        hasTimeout: false,
        continueOnError: false,
      })),
      hasOnError,
      isSingleRunMode: false,
    };
  }

  return {
    steps: [],
    hasOnError,
    isSingleRunMode: true,
  };
}
