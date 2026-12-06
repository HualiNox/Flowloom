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

export const BASIC_TEMPLATE = `// Flowloom 声明式工作流示例：设备巡检 + 持久状态去重 + 失败重试与告警钩子
interface AgentCheckResult {
  total: number;
  online: number;
  highCpuAgents: string[];
  checkedAt: string;
}

defineWorkflow({
  name: 'Agent Health Watch',
  trigger: trigger.manual(),
  overlap: 'SKIP',
  onError(err, ctx) {
    const webhook = secrets.get('ALERT_WEBHOOK');
    if (webhook) {
      notify.send({
        url: webhook,
        level: 'error',
        title: 'Workflow Failed: ' + ctx.taskId,
        text: (err.step ? '[' + err.step + '] ' : '') + err.message,
      });
    }
  },
  steps: [
    step(
      'inspect-agents',
      (ctx): AgentCheckResult => {
        const list = agents.list();
        const online = list.filter((a) => a.online);
        const highCpuAgents = online
          .filter((a) => (a.snapshot ? a.snapshot.cpuUsagePercent : 0) >= 85)
          .map((a) => a.hostname || a.id);

        ctx.log.info('Agents:', online.length + '/' + list.length, 'online');
        return {
          total: list.length,
          online: online.length,
          highCpuAgents,
          checkedAt: new Date().toISOString(),
        };
      },
      { retry: { times: 2, delayMs: 300, backoff: 'exponential' }, timeoutMs: 5000 },
    ),
    step('record-state', (_ctx, prev: AgentCheckResult) => {
      const runCount = kv.increment('check_count', 1);
      kv.set('last_checked_at', prev.checkedAt);
      return {
        ...prev,
        runCount,
      };
    }),
    step(
      'notify-alert',
      (ctx, prev: AgentCheckResult) => {
        const webhook = secrets.get('ALERT_WEBHOOK');
        if (!webhook) {
          ctx.log.warn('ALERT_WEBHOOK secret not configured, skipping webhook');
          return { notified: false, reason: 'missing_secret' };
        }
        const res = notify.send({
          url: webhook,
          level: 'warn',
          title: 'High CPU Alert',
          text: 'High CPU detected on: ' + prev.highCpuAgents.join(', '),
        });
        return { notified: res.ok, status: res.status };
      },
      {
        when: (_ctx, prev: AgentCheckResult) => prev.highCpuAgents.length > 0,
        continueOnError: true,
      },
    ),
  ],
});
`;

export const POLLING_TEMPLATE = `// 高频轮询 DSL 示例：使用 run(ctx) 单函数模式，Core 自动比对 outputChanged 与 lastChangedAt
defineWorkflow({
  id: 'health-poll',
  name: 'Health Poll',
  trigger: trigger.interval(2000),
  overlap: 'SKIP',
  enabled: true,
  run(ctx) {
    const secBucket = Math.floor(Date.now() / 5000);
    const status = secBucket % 2 === 0 ? 'STEADY' : 'ACTIVE';

    ctx.log.info('Poll tick', ctx.taskId, status);
    return {
      bucket: secBucket,
      status,
    };
  },
});
`;

export const EVENT_TEMPLATE = `// 事件响应 DSL 示例：可通过事件总线或脚本 emitEvent(...) 发送 device.alert 事件触发本流水线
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
      'notify',
      (ctx, prev: AlertInspection) => {
        ctx.log.warn('Escalating warning alert at chainDepth:', ctx.chainDepth);
        return {
          escalated: true,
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
    name: 'Agent Health Watch',
    triggerType: 'MANUAL',
    overlapPolicy: 'SKIP',
    enabled: true,
    steps: ['inspect-agents', 'record-state', 'notify-alert'],
    code: BASIC_TEMPLATE,
  },
  polling: {
    key: 'polling',
    id: 'health-poll',
    name: 'Health Poll',
    triggerType: 'INTERVAL',
    everyMs: '2000',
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
    steps: ['inspect', 'notify'],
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
