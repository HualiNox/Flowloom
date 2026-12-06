<script setup lang="ts">
/**
 * 工作流编排与执行控制台视图（IDE 双栏架构）。
 * 左侧整合「工作流列表」与「工作流配置」，居中主工作区聚焦 Monaco TypeScript 编辑器与底部输出控制台，
 * 对接 Core `/api/v1/workflows` 管理、DSL 静态解析校验、触发与运行监控接口。
 */

import {
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Clock,
  KeyRound,
  Play,
  Plus,
  Radio,
  RefreshCw,
  Save,
  Square,
  Terminal,
  Trash2,
  Workflow,
  X,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import {
  cancelWorkflowRun,
  createWorkflow,
  deleteWorkflow,
  getWorkflow,
  getWorkflowRun,
  getWorkflowRuns,
  getWorkflowRuntimeDts,
  listWorkflows,
  publishWorkflowEvent,
  runWorkflow,
  saveWorkflow,
  setWorkflowEnabled,
  validateWorkflowScript,
} from '@/api/workflow/workflowApi';
import type {
  ExecutionRun,
  OverlapPolicy,
  SaveWorkflowRequest,
  WorkflowDslMetadataDto,
  WorkflowSummary,
  WorkflowTriggerDto,
  WorkflowTriggerType,
} from '@/api/workflow/types';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCheckbox from '@/components/base/FlCheckbox.vue';
import FlInput from '@/components/base/FlInput.vue';
import FlSelect, {type FlSelectOption} from '@/components/base/FlSelect.vue';
import WorkflowScriptEditor from '@/components/workflow/WorkflowScriptEditor.vue';
import WorkflowSecretsPanel from '@/components/workflow/WorkflowSecretsPanel.vue';
import WorkflowStepTimeline from '@/components/workflow/WorkflowStepTimeline.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {applyRuntimeDts, type ScriptDiagnosticItem} from '@/utils/monacoSetup';

const POLL_INTERVAL_MS = 1500;

const BASIC_TEMPLATE = `// Flowloom 声明式工作流示例：设备巡检 + 持久状态去重 + 失败重试与告警钩子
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

const POLLING_TEMPLATE = `// 高频轮询 DSL 示例：使用 run(ctx) 单函数模式，Core 自动比对 outputChanged 与 lastChangedAt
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

const EVENT_TEMPLATE = `// 事件响应 DSL 示例：可通过顶部“发布事件”发送 device.alert 事件触发本流水线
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

const {t} = useI18n();
const router = useRouter();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();

const editorRef = ref<InstanceType<typeof WorkflowScriptEditor> | null>(null);

const loadingList = ref<boolean>(false);
const saving = ref<boolean>(false);
const validating = ref<boolean>(false);
const running = ref<boolean>(false);
const cancellingRun = ref<boolean>(false);
const deleting = ref<boolean>(false);
const confirmDelete = ref<boolean>(false);
const emittingEvent = ref<boolean>(false);

const workflows = ref<WorkflowSummary[]>([]);
const selectedId = ref<string | null>(null);
const isNewDraft = ref<boolean>(false);

const formId = ref<string>('');
const formName = ref<string>('Health Pipeline');
const formTriggerType = ref<WorkflowTriggerType>('MANUAL');
const formEveryMs = ref<string>('2000');
const formCronExpression = ref<string>('0 */5 * * * *');
const formEventType = ref<string>('device.alert');
const formOverlapPolicy = ref<OverlapPolicy>('SKIP');
const formTimeoutMs = ref<string>('');
const formEnabled = ref<boolean>(true);
const formCode = ref<string>(BASIC_TEMPLATE);
const editorKey = ref<string>('draft-init');

const activeHasDsl = ref<boolean>(true);
const activeDslSteps = ref<string[]>(['collect', 'summarize']);

const tsDiagnostics = ref<ScriptDiagnosticItem[]>([]);
const historyRuns = ref<ExecutionRun[]>([]);
const inspectedRun = ref<ExecutionRun | null>(null);
const activeAsyncRunId = ref<string | null>(null);
const activeTab = ref<'output' | 'history'>('output');
const consoleExpanded = ref<boolean>(true);

const showEventPanel = ref<boolean>(false);
const showSecretsPanel = ref<boolean>(false);
const eventInputType = ref<string>('device.alert');
const eventInputPayload = ref<string>(
  '{\n  "level": "warn",\n  "message": "check required"\n}',
);

const errorBanner = ref<string | null>(null);
const infoBanner = ref<string | null>(null);
const dtsWarning = ref<string | null>(null);

let pollTimer: ReturnType<typeof setInterval> | null = null;

const selectedSummary = computed<WorkflowSummary | null>(() => {
  if (isNewDraft.value || !selectedId.value) {
    return null;
  }
  return workflows.value.find((w) => w.definition.id === selectedId.value) ?? null;
});

const triggerOptions = computed<FlSelectOption[]>(() => [
  {value: 'MANUAL', label: t('workflows.triggers.MANUAL')},
  {value: 'INTERVAL', label: t('workflows.triggers.INTERVAL')},
  {value: 'CRON', label: t('workflows.triggers.CRON')},
  {value: 'EVENT', label: t('workflows.triggers.EVENT')},
]);

const overlapOptions = computed<FlSelectOption[]>(() => [
  {value: 'SKIP', label: t('workflows.overlapPolicies.SKIP')},
  {value: 'ALLOW_PARALLEL', label: t('workflows.overlapPolicies.ALLOW_PARALLEL')},
]);

const tsErrors = computed(() =>
  tsDiagnostics.value.filter((item) => item.severity === 'error'),
);

const shouldPollLive = computed<boolean>(() => {
  if (activeAsyncRunId.value) {
    return true;
  }
  const snap = selectedSummary.value?.snapshot;
  const def = selectedSummary.value?.definition;
  if (!snap || !def) {
    return false;
  }
  return (
    snap.activeRuns > 0 ||
    (def.enabled && def.trigger.type === 'INTERVAL')
  );
});

watch(shouldPollLive, (active) => {
  if (active) {
    startLivePoll();
  } else {
    stopLivePoll();
  }
});

function startLivePoll(): void {
  if (pollTimer !== null) {
    return;
  }
  pollTimer = setInterval(() => {
    void pollSelectedWorkflow();
  }, POLL_INTERVAL_MS);
}

function stopLivePoll(): void {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

async function handleApiAuthError(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    clearLocalSession();
    await router.replace({name: ROUTE_NAMES.LOGIN});
    return true;
  }
  if (
    error.status === 403 &&
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
  ) {
    try {
      await refreshStatus();
      await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
    } catch {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
    }
    return true;
  }
  return false;
}

function resolveErrorText(error: unknown, fallback: string): string {
  if (error instanceof ApiRequestError) {
    return error.message || fallback;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return fallback;
}

function applyTriggerToForm(trigger: WorkflowTriggerDto): void {
  formTriggerType.value = trigger.type;
  if (trigger.type === 'INTERVAL') {
    formEveryMs.value = trigger.everyMs ? String(trigger.everyMs) : '1000';
  } else if (trigger.type === 'CRON') {
    formCronExpression.value = trigger.cronExpression ?? '0 */5 * * * *';
  } else if (trigger.type === 'EVENT') {
    formEventType.value = trigger.eventType ?? 'device.alert';
  }
}

function applyDslToForm(dsl: WorkflowDslMetadataDto): void {
  activeHasDsl.value = true;
  activeDslSteps.value = [...(dsl.steps ?? [])];

  if (isNewDraft.value && dsl.id) {
    formId.value = dsl.id;
  }
  if (dsl.name) {
    formName.value = dsl.name;
  }
  if (dsl.trigger) {
    applyTriggerToForm(dsl.trigger);
  }
  if (dsl.overlapPolicy) {
    formOverlapPolicy.value = dsl.overlapPolicy;
  }
  if (dsl.enabled !== null && dsl.enabled !== undefined) {
    formEnabled.value = dsl.enabled;
  }
  if (dsl.timeoutMs !== null && dsl.timeoutMs !== undefined) {
    formTimeoutMs.value = String(dsl.timeoutMs);
  }
}

function applySummaryToForm(
  summary: WorkflowSummary,
  options: {preserveEditor?: boolean} = {},
): void {
  const def = summary.definition;
  isNewDraft.value = false;
  selectedId.value = def.id;
  confirmDelete.value = false;

  formId.value = def.id;
  formName.value = def.name;
  applyTriggerToForm(def.trigger);
  formOverlapPolicy.value = def.overlapPolicy;
  formTimeoutMs.value = def.timeoutMs ? String(def.timeoutMs) : '';
  formEnabled.value = def.enabled;
  activeHasDsl.value = Boolean(def.hasDsl);
  activeDslSteps.value = [...(def.steps ?? [])];

  if (!options.preserveEditor) {
    formCode.value = def.sourceCode || def.script;
    editorKey.value = def.id;
  }

  inspectedRun.value = summary.snapshot.lastRun ?? null;
}

function startNewDraft(preset: 'basic' | 'polling' | 'event' = 'basic'): void {
  isNewDraft.value = true;
  selectedId.value = null;
  confirmDelete.value = false;
  activeAsyncRunId.value = null;
  errorBanner.value = null;
  infoBanner.value = null;
  historyRuns.value = [];
  inspectedRun.value = null;

  if (preset === 'polling') {
    formId.value = 'health-poll';
    formName.value = 'Health Poll';
    formTriggerType.value = 'INTERVAL';
    formEveryMs.value = '2000';
    formOverlapPolicy.value = 'SKIP';
    formEnabled.value = true;
    formCode.value = POLLING_TEMPLATE;
    activeHasDsl.value = true;
    activeDslSteps.value = [];
  } else if (preset === 'event') {
    formId.value = 'event-handler';
    formName.value = 'Event Handler';
    formTriggerType.value = 'EVENT';
    formEventType.value = 'device.alert';
    formOverlapPolicy.value = 'ALLOW_PARALLEL';
    formEnabled.value = true;
    formCode.value = EVENT_TEMPLATE;
    activeHasDsl.value = true;
    activeDslSteps.value = ['inspect', 'notify'];
  } else {
    formId.value = '';
    formName.value = 'Health Pipeline';
    formTriggerType.value = 'MANUAL';
    formOverlapPolicy.value = 'SKIP';
    formEnabled.value = true;
    formCode.value = BASIC_TEMPLATE;
    activeHasDsl.value = true;
    activeDslSteps.value = ['collect', 'summarize'];
  }

  formTimeoutMs.value = '';
  editorKey.value = `draft-${Date.now()}`;
}

async function selectWorkflow(summary: WorkflowSummary): Promise<void> {
  errorBanner.value = null;
  infoBanner.value = null;
  activeAsyncRunId.value = null;
  applySummaryToForm(summary);
  await loadSelectedHistory(summary.definition.id);
}

async function loadSelectedHistory(workflowId: string): Promise<void> {
  try {
    const res = await getWorkflowRuns(workflowId, 30);
    historyRuns.value = [...res.items].reverse();
    if (!inspectedRun.value && historyRuns.value.length > 0) {
      inspectedRun.value = historyRuns.value[0] ?? null;
    }
  } catch (error) {
    await handleApiAuthError(error);
  }
}

/** 加载 Core 下发的运行时类型声明；失败不阻断编辑，仅降级为无类型提示 */
async function loadRuntimeDts(): Promise<void> {
  dtsWarning.value = null;
  try {
    const res = await getWorkflowRuntimeDts();
    applyRuntimeDts(res.version, res.libs);
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    dtsWarning.value = resolveErrorText(error, t('workflows.dtsLoadError'));
  }
}

async function fetchWorkflows(): Promise<void> {
  loadingList.value = true;
  errorBanner.value = null;
  try {
    const res = await listWorkflows();
    workflows.value = res.items;

    if (!isNewDraft.value) {
      const current = res.items.find((item) => item.definition.id === selectedId.value);
      if (current) {
        applySummaryToForm(current);
        await loadSelectedHistory(current.definition.id);
      } else if (res.items.length > 0 && res.items[0]) {
        await selectWorkflow(res.items[0]);
      } else {
        startNewDraft('basic');
      }
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, t('workflows.loadError'));
  } finally {
    loadingList.value = false;
  }
}

async function pollSelectedWorkflow(): Promise<void> {
  if (activeAsyncRunId.value) {
    try {
      const run = await getWorkflowRun(activeAsyncRunId.value);
      inspectedRun.value = run;
      if (
        run.status !== 'PENDING' &&
        run.status !== 'RUNNING'
      ) {
        activeAsyncRunId.value = null;
      }
    } catch {
      activeAsyncRunId.value = null;
    }
  }

  const targetId = selectedId.value;
  if (!targetId || isNewDraft.value) {
    return;
  }

  try {
    const [freshSummary, freshRuns] = await Promise.all([
      getWorkflow(targetId),
      getWorkflowRuns(targetId, 30),
    ]);
    workflows.value = workflows.value.map((item) =>
      item.definition.id === targetId ? freshSummary : item,
    );
    historyRuns.value = [...freshRuns.items].reverse();
    if (!activeAsyncRunId.value && freshSummary.snapshot.lastRun) {
      const currentInspected = inspectedRun.value;
      const updatedInspected = currentInspected
        ? freshRuns.items.find((r) => r.runId === currentInspected.runId)
        : undefined;
      inspectedRun.value =
        updatedInspected ?? freshSummary.snapshot.lastRun;
    }
  } catch {
    // 轮询保持静默
  }
}

function buildTriggerDto(): WorkflowTriggerDto {
  switch (formTriggerType.value) {
    case 'INTERVAL': {
      const ms = Number(formEveryMs.value);
      return {
        type: 'INTERVAL',
        everyMs: Number.isFinite(ms) ? Math.floor(ms) : 0,
        initialDelayMs: 0,
      };
    }
    case 'CRON':
      return {
        type: 'CRON',
        cronExpression: formCronExpression.value.trim(),
      };
    case 'EVENT':
      return {
        type: 'EVENT',
        eventType: formEventType.value.trim(),
      };
    default:
      return {type: 'MANUAL'};
  }
}

async function compileCurrentScript(): Promise<string | null> {
  if (!editorRef.value) {
    return formCode.value;
  }
  const {js, diagnostics} = await editorRef.value.compileToJs();
  tsDiagnostics.value = diagnostics;
  const errors = diagnostics.filter((d) => d.severity === 'error');
  if (errors.length > 0) {
    const first = errors[0];
    errorBanner.value = first
      ? `${t('workflows.tsDiagnosticsError')} (L${first.line}:${first.column} ${first.message})`
      : t('workflows.tsDiagnosticsError');
    return null;
  }
  return js;
}

async function handleValidate(): Promise<void> {
  if (validating.value) {
    return;
  }
  validating.value = true;
  errorBanner.value = null;
  infoBanner.value = null;
  try {
    const compiledJs = await compileCurrentScript();
    if (compiledJs === null) {
      return;
    }
    const res = await validateWorkflowScript(
      compiledJs,
      `${formId.value.trim() || 'workflow'}.js`,
    );
    if (res.valid) {
      if (res.hasDsl && res.dsl) {
        applyDslToForm(res.dsl);
        infoBanner.value = t('workflows.validationDslPassed', {
          steps: res.dsl.steps.length,
        });
      } else {
        activeHasDsl.value = false;
        activeDslSteps.value = [];
        infoBanner.value = t('workflows.validationPassed');
      }
    } else {
      errorBanner.value = t('workflows.validationFailed', {
        message: res.errorMessage ?? 'Syntax error',
      });
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Validation failed');
  } finally {
    validating.value = false;
  }
}

async function persistWorkflow(silentSuccess = false): Promise<WorkflowSummary | null> {
  const compiledJs = await compileCurrentScript();
  if (compiledJs === null) {
    return null;
  }

  const parsedTimeout = formTimeoutMs.value.trim()
    ? Number(formTimeoutMs.value.trim())
    : null;

  const payload: SaveWorkflowRequest = {
    id: formId.value.trim() || undefined,
    name: formName.value.trim() || 'Untitled Workflow',
    script: compiledJs,
    sourceCode: formCode.value,
    trigger: buildTriggerDto(),
    overlapPolicy: formOverlapPolicy.value,
    enabled: formEnabled.value,
    timeoutMs:
      parsedTimeout !== null && Number.isFinite(parsedTimeout)
        ? Math.floor(parsedTimeout)
        : null,
  };

  const saved =
    isNewDraft.value || !selectedId.value
      ? await createWorkflow(payload)
      : await saveWorkflow(selectedId.value, payload);

  const exists = workflows.value.some(
    (w) => w.definition.id === saved.definition.id,
  );
  if (exists) {
    workflows.value = workflows.value.map((w) =>
      w.definition.id === saved.definition.id ? saved : w,
    );
  } else {
    workflows.value = [...workflows.value, saved].sort((a, b) =>
      a.definition.id.localeCompare(b.definition.id),
    );
  }

  applySummaryToForm(saved, {preserveEditor: true});

  if (!silentSuccess) {
    infoBanner.value = t('workflows.saveSuccess');
  }
  return saved;
}

async function handleSave(): Promise<void> {
  if (saving.value) {
    return;
  }
  saving.value = true;
  errorBanner.value = null;
  infoBanner.value = null;
  try {
    const saved = await persistWorkflow(false);
    if (saved) {
      await loadSelectedHistory(saved.definition.id);
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Failed to deploy workflow');
  } finally {
    saving.value = false;
  }
}

async function handleRun(asyncMode: boolean): Promise<void> {
  if (running.value) {
    return;
  }
  running.value = true;
  errorBanner.value = null;
  infoBanner.value = null;
  try {
    const saved = await persistWorkflow(true);
    if (!saved) {
      return;
    }
    const targetId = saved.definition.id;
    const run = await runWorkflow(targetId, {async: asyncMode});
    inspectedRun.value = run;
    activeTab.value = 'output';
    consoleExpanded.value = true;

    if (run.status === 'PENDING' || run.status === 'RUNNING') {
      activeAsyncRunId.value = run.runId;
    } else {
      activeAsyncRunId.value = null;
    }

    await pollSelectedWorkflow();
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Execution failed');
  } finally {
    running.value = false;
  }
}

async function handleCancelActiveRun(): Promise<void> {
  const runId = activeAsyncRunId.value ?? inspectedRun.value?.runId;
  if (!runId || cancellingRun.value) {
    return;
  }
  cancellingRun.value = true;
  try {
    await cancelWorkflowRun(runId);
    await pollSelectedWorkflow();
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Failed to cancel run');
  } finally {
    cancellingRun.value = false;
  }
}

async function handleToggleEnabled(nextValue: boolean): Promise<void> {
  formEnabled.value = nextValue;
  if (isNewDraft.value || !selectedId.value) {
    return;
  }
  try {
    const updated = await setWorkflowEnabled(selectedId.value, nextValue);
    workflows.value = workflows.value.map((w) =>
      w.definition.id === updated.definition.id ? updated : w,
    );
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    formEnabled.value = !nextValue;
    errorBanner.value = resolveErrorText(error, 'Failed to update status');
  }
}

async function handleDelete(): Promise<void> {
  if (isNewDraft.value || !selectedId.value || deleting.value) {
    return;
  }
  deleting.value = true;
  errorBanner.value = null;
  infoBanner.value = null;
  const targetId = selectedId.value;
  try {
    await deleteWorkflow(targetId);
    workflows.value = workflows.value.filter(
      (item) => item.definition.id !== targetId,
    );
    confirmDelete.value = false;
    activeAsyncRunId.value = null;
    if (workflows.value.length > 0 && workflows.value[0]) {
      await selectWorkflow(workflows.value[0]);
    } else {
      startNewDraft('basic');
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Failed to delete workflow');
  } finally {
    deleting.value = false;
  }
}

async function handlePublishEvent(): Promise<void> {
  if (emittingEvent.value) {
    return;
  }
  errorBanner.value = null;
  infoBanner.value = null;

  let parsedPayload: Record<string, unknown> = {};
  const rawJson = eventInputPayload.value.trim();
  if (rawJson) {
    try {
      const parsed = JSON.parse(rawJson) as unknown;
      if (
        typeof parsed !== 'object' ||
        parsed === null ||
        Array.isArray(parsed)
      ) {
        errorBanner.value = t('workflows.eventPanel.invalidJson');
        return;
      }
      parsedPayload = parsed as Record<string, unknown>;
    } catch {
      errorBanner.value = t('workflows.eventPanel.invalidJson');
      return;
    }
  }

  emittingEvent.value = true;
  try {
    const res = await publishWorkflowEvent(
      eventInputType.value.trim(),
      parsedPayload,
    );
    infoBanner.value = t('workflows.eventPanel.emittedSummary', {
      count: res.launches.length,
    });
    setTimeout(() => {
      void pollSelectedWorkflow();
    }, 250);
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Failed to emit event');
  } finally {
    emittingEvent.value = false;
  }
}

function formatTriggerBadge(trigger: WorkflowTriggerDto): string {
  switch (trigger.type) {
    case 'INTERVAL':
      return `${trigger.everyMs ?? 0}ms`;
    case 'CRON':
      return trigger.cronExpression ?? 'Cron';
    case 'EVENT':
      return `Event: ${trigger.eventType ?? '*'}`;
    default:
      return t('workflows.triggers.MANUAL');
  }
}

function formatJsonValue(value: unknown): string {
  if (value === undefined) {
    return 'undefined';
  }
  if (typeof value === 'string') {
    return value;
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

function formatRunStepsSummary(run: ExecutionRun): string | null {
  const steps = run.steps;
  if (!steps || steps.length === 0) {
    return null;
  }
  const failed = steps.find((s) => s.status === 'FAILED');
  if (failed) {
    return t('workflows.steps.summaryFailedAt', {step: failed.name});
  }
  return t('workflows.steps.summaryCount', {count: steps.length});
}

function formatTimestamp(iso?: string | null): string {
  if (!iso) {
    return '—';
  }
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return iso;
  }
  return d.toLocaleTimeString();
}

onMounted(async () => {
  await loadRuntimeDts();
  await fetchWorkflows();
});

onUnmounted(() => {
  stopLivePoll();
});
</script>

<template>
  <div class="wf-workbench">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="ghost"
        size="sm"
        :disabled="loggingOut"
        @click="showSecretsPanel = true"
      >
        <KeyRound :size="14" aria-hidden="true" />
        <span>{{ t('workflows.secrets.openAction') }}</span>
      </FlButton>

      <FlButton
        variant="ghost"
        size="sm"
        :disabled="loggingOut"
        @click="showEventPanel = !showEventPanel"
      >
        <Radio :size="14" aria-hidden="true" />
        <span>{{ t('workflows.emitEventToggle') }}</span>
      </FlButton>

      <FlButton
        variant="secondary"
        size="sm"
        :loading="loadingList"
        :disabled="loggingOut"
        @click="fetchWorkflows"
      >
        <RefreshCw v-if="!loadingList" :size="14" aria-hidden="true" />
        <span>{{ t('workflows.refreshAction') }}</span>
      </FlButton>

      <FlButton
        variant="primary"
        size="sm"
        :disabled="loggingOut"
        @click="startNewDraft('basic')"
      >
        <Plus :size="14" aria-hidden="true" />
        <span>{{ t('workflows.newAction') }}</span>
      </FlButton>
    </Teleport>

    <div class="wf-shell">
      <!-- 左侧边栏：上方工作流列表 + 下方工作流配置 -->
      <aside class="wf-left-rail">
        <!-- 工作流列表区块 -->
        <section class="wf-rail-list-section">
          <div class="wf-rail-header">
            <div class="wf-rail-header__left">
              <span class="wf-rail-title">{{ t('workflows.listTitle') }}</span>
              <span class="wf-count-pill">{{ workflows.length }}</span>
            </div>
            <button
              type="button"
              class="wf-icon-text-btn"
              :title="t('workflows.newAction')"
              @click="startNewDraft('basic')"
            >
              <Plus :size="13" aria-hidden="true" />
              <span>{{ t('workflows.newAction') }}</span>
            </button>
          </div>

          <div
            v-if="loadingList && workflows.length === 0"
            class="wf-rail-empty"
          >
            {{ t('workflows.loadingList') }}
          </div>

          <div v-else-if="workflows.length === 0" class="wf-rail-empty">
            <Workflow :size="16" aria-hidden="true" />
            <span>{{ t('workflows.emptyTitle') }}</span>
          </div>

          <ul v-else class="wf-task-list">
            <li v-for="item in workflows" :key="item.definition.id">
              <button
                type="button"
                :class="[
                  'wf-task-item',
                  {
                    'wf-task-item--active':
                      !isNewDraft && selectedId === item.definition.id,
                  },
                ]"
                @click="selectWorkflow(item)"
              >
                <div class="wf-task-item__row">
                  <span
                    :class="[
                      'wf-dot',
                      item.snapshot.activeRuns > 0
                        ? 'wf-dot--pulse'
                        : item.definition.enabled
                          ? 'wf-dot--on'
                          : 'wf-dot--off',
                    ]"
                  />
                  <span class="wf-task-item__name">{{
                    item.definition.name
                  }}</span>
                  <span
                    v-if="item.definition.hasDsl"
                    class="wf-dsl-pill"
                  >
                    {{ t('workflows.dslTag') }}
                  </span>
                  <span
                    v-if="item.snapshot.lastRun"
                    :class="[
                      'wf-mini-status',
                      item.snapshot.lastRun.status === 'SUCCEEDED'
                        ? 'wf-mini-status--ok'
                        : 'wf-mini-status--dim',
                    ]"
                  >
                    {{
                      t(`workflows.statusLabels.${item.snapshot.lastRun.status}`)
                    }}
                  </span>
                </div>
                <div class="wf-task-item__sub">
                  <code>{{ item.definition.id }}</code>
                  <span>·</span>
                  <span>{{ formatTriggerBadge(item.definition.trigger) }}</span>
                  <template v-if="item.definition.steps && item.definition.steps.length > 0">
                    <span>·</span>
                    <span>{{
                      t('workflows.dslStepsCount', {
                        count: item.definition.steps.length,
                      })
                    }}</span>
                  </template>
                  <span class="wf-task-item__runs">
                    {{
                      t('workflows.totalRunsLabel', {
                        count: item.snapshot.totalRuns,
                      })
                    }}
                  </span>
                </div>
              </button>
            </li>
          </ul>

          <div class="wf-templates-bar">
            <span class="wf-templates-bar__label">{{
              t('workflows.templatesTitle')
            }}</span>
            <div class="wf-templates-bar__chips">
              <button
                type="button"
                class="wf-chip-btn"
                @click="startNewDraft('basic')"
              >
                {{ t('workflows.templates.basic') }}
              </button>
              <button
                type="button"
                class="wf-chip-btn"
                @click="startNewDraft('polling')"
              >
                {{ t('workflows.templates.polling') }}
              </button>
              <button
                type="button"
                class="wf-chip-btn"
                @click="startNewDraft('event')"
              >
                {{ t('workflows.templates.event') }}
              </button>
            </div>
          </div>
        </section>

        <!-- 左侧下半部分：当前工作流配置表单 -->
        <section class="wf-rail-config-section">
          <div class="wf-rail-header wf-rail-header--config">
            <div class="wf-rail-header__left">
              <span class="wf-rail-title">{{ t('workflows.configTitle') }}</span>
              <span v-if="activeHasDsl" class="wf-dsl-pill">
                {{ t('workflows.dslTag') }}
              </span>
            </div>
            <FlBadge variant="outline">
              <template v-if="isNewDraft">{{
                t('workflows.unsavedTag')
              }}</template>
              <code v-else>{{ selectedId }}</code>
            </FlBadge>
          </div>

          <div v-if="activeHasDsl" class="wf-dsl-summary">
            <span class="wf-dsl-summary__hint">{{
              t('workflows.dslSyncedHint')
            }}</span>
            <div
              v-if="activeDslSteps.length > 0"
              class="wf-dsl-summary__steps"
            >
              <span
                v-for="(stepName, idx) in activeDslSteps"
                :key="`${stepName}-${idx}`"
                class="wf-dsl-step-chip"
              >
                {{ idx + 1 }}. {{ stepName }}
              </span>
            </div>
          </div>

          <div class="wf-config-form">
            <FlInput
              v-model="formName"
              :label="t('workflows.form.nameLabel')"
              :placeholder="t('workflows.form.namePlaceholder')"
            />

            <FlInput
              v-model="formId"
              :label="t('workflows.form.idLabel')"
              :placeholder="t('workflows.form.idPlaceholder')"
              :disabled="!isNewDraft"
            />

            <div
              :class="[
                'wf-config-pair',
                {'wf-config-pair--single': formTriggerType === 'MANUAL'},
              ]"
            >
              <FlSelect
                v-model="formTriggerType"
                :label="t('workflows.form.triggerTypeLabel')"
                :options="triggerOptions"
              />

              <FlInput
                v-if="formTriggerType === 'INTERVAL'"
                v-model="formEveryMs"
                inputmode="numeric"
                :label="t('workflows.form.everyMsLabel')"
                :placeholder="t('workflows.form.everyMsPlaceholder')"
              />
              <FlInput
                v-else-if="formTriggerType === 'CRON'"
                v-model="formCronExpression"
                :label="t('workflows.form.cronLabel')"
                :placeholder="t('workflows.form.cronPlaceholder')"
              />
              <FlInput
                v-else-if="formTriggerType === 'EVENT'"
                v-model="formEventType"
                :label="t('workflows.form.eventTypeLabel')"
                :placeholder="t('workflows.form.eventTypePlaceholder')"
              />
            </div>

            <div class="wf-config-pair">
              <FlSelect
                v-model="formOverlapPolicy"
                :label="t('workflows.form.overlapLabel')"
                :options="overlapOptions"
              />
              <FlInput
                v-model="formTimeoutMs"
                inputmode="numeric"
                :label="t('workflows.form.timeoutLabel')"
                :placeholder="t('workflows.form.timeoutPlaceholder')"
              />
            </div>

            <div class="wf-config-footer">
              <FlCheckbox
                :model-value="formEnabled"
                :label="t('workflows.form.enabledLabel')"
                @update:model-value="handleToggleEnabled"
              />

              <div
                v-if="!isNewDraft && selectedId"
                class="wf-config-footer__delete"
              >
                <template v-if="confirmDelete">
                  <FlButton
                    variant="danger"
                    size="sm"
                    :loading="deleting"
                    @click="handleDelete"
                  >
                    {{ t('workflows.actions.confirmDelete') }}
                  </FlButton>
                  <FlButton
                    variant="ghost"
                    size="sm"
                    :disabled="deleting"
                    @click="confirmDelete = false"
                  >
                    {{ t('workflows.actions.cancelDelete') }}
                  </FlButton>
                </template>
                <FlButton
                  v-else
                  variant="ghost"
                  size="sm"
                  @click="confirmDelete = true"
                >
                  <Trash2 :size="13" aria-hidden="true" />
                  <span>{{ t('workflows.actions.deleteAction') }}</span>
                </FlButton>
              </div>
            </div>
          </div>
        </section>
      </aside>

      <!-- 居中主编辑器与执行控制台工作区 -->
      <section class="wf-center-pane">
        <!-- 顶部集成操作栏 -->
        <header class="wf-toolbar">
          <div class="wf-toolbar__identity">
            <span class="wf-toolbar__name">{{
              formName || 'Untitled Workflow'
            }}</span>
            <code class="wf-toolbar__id">{{
              isNewDraft ? t('workflows.unsavedTag') : selectedId
            }}</code>
            <FlBadge v-if="activeHasDsl" variant="outline">
              {{
                activeDslSteps.length > 0
                  ? `${t('workflows.dslTag')} · ${t('workflows.dslStepsCount', {count: activeDslSteps.length})}`
                  : t('workflows.dslTag')
              }}
            </FlBadge>
            <FlBadge
              v-if="selectedSummary && selectedSummary.snapshot.activeRuns > 0"
              variant="solid"
            >
              {{ t('workflows.runningTag') }} ({{
                selectedSummary.snapshot.activeRuns
              }})
            </FlBadge>
            <span class="wf-toolbar__hint">{{
              t('workflows.editorHint')
            }}</span>
          </div>

          <div class="wf-toolbar__actions">
            <FlButton
              variant="ghost"
              size="sm"
              :loading="validating"
              @click="handleValidate"
            >
              <CheckCircle2 v-if="!validating" :size="14" aria-hidden="true" />
              <span>{{
                validating
                  ? t('workflows.actions.validating')
                  : t('workflows.actions.validate')
              }}</span>
            </FlButton>

            <FlButton
              variant="secondary"
              size="sm"
              :loading="saving"
              @click="handleSave"
            >
              <Save v-if="!saving" :size="14" aria-hidden="true" />
              <span>{{
                saving
                  ? t('workflows.actions.saving')
                  : t('workflows.actions.save')
              }}</span>
            </FlButton>

            <FlButton
              v-if="
                activeAsyncRunId ||
                (selectedSummary && selectedSummary.snapshot.activeRuns > 0)
              "
              variant="secondary"
              size="sm"
              :loading="cancellingRun"
              @click="handleCancelActiveRun"
            >
              <Square v-if="!cancellingRun" :size="13" aria-hidden="true" />
              <span>{{ t('workflows.actions.cancelRun') }}</span>
            </FlButton>

            <FlButton
              variant="secondary"
              size="sm"
              :loading="running"
              @click="handleRun(true)"
            >
              <Clock v-if="!running" :size="14" aria-hidden="true" />
              <span>{{ t('workflows.actions.runAsync') }}</span>
            </FlButton>

            <FlButton
              variant="primary"
              size="sm"
              :loading="running"
              @click="handleRun(false)"
            >
              <Play v-if="!running" :size="14" aria-hidden="true" />
              <span>{{
                running
                  ? t('workflows.actions.running')
                  : t('workflows.actions.runSync')
              }}</span>
            </FlButton>
          </div>
        </header>

        <!-- 可折叠事件发布调试条 -->
        <Transition name="fl-fade-slide">
          <div v-if="showEventPanel" class="wf-event-drawer">
            <div class="wf-event-drawer__head">
              <span class="wf-event-drawer__title">{{
                t('workflows.eventPanel.title')
              }}</span>
              <button
                type="button"
                class="wf-dismiss-btn"
                :aria-label="t('workflows.closeAlert')"
                @click="showEventPanel = false"
              >
                <X :size="14" aria-hidden="true" />
              </button>
            </div>
            <div class="wf-event-drawer__grid">
              <FlInput
                v-model="eventInputType"
                :label="t('workflows.eventPanel.eventTypeLabel')"
                :placeholder="t('workflows.eventPanel.eventTypePlaceholder')"
              />
              <div class="wf-field-col">
                <label class="wf-field-label">{{
                  t('workflows.eventPanel.payloadLabel')
                }}</label>
                <textarea
                  v-model="eventInputPayload"
                  rows="2"
                  class="wf-json-textarea"
                  spellcheck="false"
                />
              </div>
              <FlButton
                variant="primary"
                size="sm"
                :loading="emittingEvent"
                @click="handlePublishEvent"
              >
                <Radio v-if="!emittingEvent" :size="14" aria-hidden="true" />
                <span>{{
                  emittingEvent
                    ? t('workflows.eventPanel.emitting')
                    : t('workflows.eventPanel.emitAction')
                }}</span>
              </FlButton>
            </div>
          </div>
        </Transition>

        <!-- 紧凑通知条 -->
        <div v-if="errorBanner || infoBanner" class="wf-notice-strip">
          <FlAlert v-if="dtsWarning" variant="info">
            {{ dtsWarning }}
          </FlAlert>

          <FlAlert v-if="errorBanner" variant="error">
            <div class="wf-alert-row">
              <span>{{ errorBanner }}</span>
              <button
                type="button"
                class="wf-dismiss-btn"
                :aria-label="t('workflows.closeAlert')"
                @click="errorBanner = null"
              >
                <X :size="13" aria-hidden="true" />
              </button>
            </div>
          </FlAlert>
          <FlAlert v-if="infoBanner" variant="info">
            <div class="wf-alert-row">
              <span>{{ infoBanner }}</span>
              <button
                type="button"
                class="wf-dismiss-btn"
                :aria-label="t('workflows.closeAlert')"
                @click="infoBanner = null"
              >
                <X :size="13" aria-hidden="true" />
              </button>
            </div>
          </FlAlert>
        </div>

        <!-- 居中主角：Monaco TypeScript 编辑器 -->
        <div class="wf-editor-stage">
          <WorkflowScriptEditor
            ref="editorRef"
            v-model="formCode"
            :model-key="editorKey"
            borderless
            height="100%"
            @diagnostics="tsDiagnostics = $event"
          />

          <div v-if="tsErrors.length > 0" class="wf-diag-bar">
            <div
              v-for="(diag, index) in tsErrors"
              :key="index"
              class="wf-diag-item"
            >
              <code>L{{ diag.line }}:{{ diag.column }}</code>
              <span>{{ diag.message }}</span>
            </div>
          </div>
        </div>

        <!-- 底部停靠控制台：输出、日志、指标与历史 -->
        <section
          :class="[
            'wf-console-dock',
            {'wf-console-dock--collapsed': !consoleExpanded},
          ]"
        >
          <div class="wf-console-dock__bar">
            <div class="wf-tabs">
              <button
                type="button"
                :class="[
                  'wf-tab',
                  {'wf-tab--active': activeTab === 'output'},
                ]"
                @click="
                  activeTab = 'output';
                  consoleExpanded = true;
                "
              >
                <Terminal :size="13" aria-hidden="true" />
                <span>{{ t('workflows.tabs.output') }}</span>
              </button>
              <button
                type="button"
                :class="[
                  'wf-tab',
                  {'wf-tab--active': activeTab === 'history'},
                ]"
                @click="
                  activeTab = 'history';
                  consoleExpanded = true;
                "
              >
                <Clock :size="13" aria-hidden="true" />
                <span>{{
                  t('workflows.tabs.history', {count: historyRuns.length})
                }}</span>
              </button>
            </div>

            <div class="wf-console-dock__right">
              <div v-if="selectedSummary" class="wf-inline-stats">
                <span class="wf-stat-chip">
                  <em>{{ t('workflows.stats.total') }}</em>
                  <strong>{{ selectedSummary.snapshot.totalRuns }}</strong>
                </span>
                <span class="wf-stat-chip">
                  <em>{{ t('workflows.stats.succeeded') }}</em>
                  <strong>{{ selectedSummary.snapshot.succeededRuns }}</strong>
                </span>
                <span class="wf-stat-chip">
                  <em>{{ t('workflows.stats.failed') }}</em>
                  <strong>{{ selectedSummary.snapshot.failedRuns }}</strong>
                </span>
                <span class="wf-stat-chip wf-stat-chip--hide-sm">
                  <em>{{ t('workflows.stats.lastChanged') }}</em>
                  <strong>{{
                    selectedSummary.snapshot.lastChangedAt
                      ? formatTimestamp(selectedSummary.snapshot.lastChangedAt)
                      : t('workflows.stats.noChangeYet')
                  }}</strong>
                </span>
              </div>

              <button
                type="button"
                class="wf-dock-toggle"
                :aria-label="
                  consoleExpanded
                    ? t('workflows.consoleCollapse')
                    : t('workflows.consoleExpand')
                "
                :title="
                  consoleExpanded
                    ? t('workflows.consoleCollapse')
                    : t('workflows.consoleExpand')
                "
                @click="consoleExpanded = !consoleExpanded"
              >
                <ChevronDown
                  v-if="consoleExpanded"
                  :size="15"
                  aria-hidden="true"
                />
                <ChevronUp v-else :size="15" aria-hidden="true" />
              </button>
            </div>
          </div>

          <div v-if="consoleExpanded" class="wf-console-dock__body">
            <div v-if="activeTab === 'output'" class="wf-output-pane">
              <p v-if="!inspectedRun" class="wf-muted-empty">
                {{ t('workflows.outputEmpty') }}
              </p>
              <template v-else>
                <div class="wf-run-meta-line">
                  <FlBadge
                    :variant="
                      inspectedRun.status === 'SUCCEEDED' ? 'solid' : 'outline'
                    "
                  >
                    {{ t(`workflows.statusLabels.${inspectedRun.status}`) }}
                  </FlBadge>
                  <span class="wf-meta-pill">
                    <em>{{ t('workflows.runMeta.source') }}</em>
                    <strong>{{
                      t(`workflows.sourceLabels.${inspectedRun.triggerSource}`)
                    }}</strong>
                  </span>
                  <span class="wf-meta-pill">
                    <em>{{ t('workflows.runMeta.duration') }}</em>
                    <strong>{{ inspectedRun.durationMs ?? '—' }} ms</strong>
                  </span>
                  <span class="wf-meta-pill">
                    <em>{{ t('workflows.runMeta.instructions') }}</em>
                    <strong>{{
                      inspectedRun.instructionsExecuted ?? '—'
                    }}</strong>
                  </span>
                  <span class="wf-meta-pill">
                    <em>{{ t('workflows.runMeta.changed') }}</em>
                    <strong>{{
                      inspectedRun.outputChanged
                        ? t('workflows.runMeta.changedYes')
                        : t('workflows.runMeta.changedNo')
                    }}</strong>
                  </span>
                  <span class="wf-meta-pill">
                    <em>{{ t('workflows.runMeta.runId') }}</em>
                    <code>{{ inspectedRun.runId.slice(0, 8) }}</code>
                  </span>
                </div>

                <div v-if="inspectedRun.errorMessage" class="wf-run-error">
                  <strong>{{
                    inspectedRun.errorCode || t('workflows.runMeta.error')
                  }}</strong>
                  <pre>{{ inspectedRun.errorMessage }}</pre>
                </div>

                <WorkflowStepTimeline
                  v-if="inspectedRun.steps && inspectedRun.steps.length > 0"
                  :steps="inspectedRun.steps"
                  :total-duration-ms="inspectedRun.durationMs"
                />

                <div class="wf-output-columns">
                  <div class="wf-code-block">
                    <div class="wf-code-block__label">
                      {{ t('workflows.runMeta.returnValue') }}
                    </div>
                    <pre>{{ formatJsonValue(inspectedRun.output) }}</pre>
                  </div>

                  <div class="wf-code-block">
                    <div class="wf-code-block__label">
                      {{ t('workflows.runMeta.logs') }}
                    </div>
                    <p
                      v-if="inspectedRun.logs.length === 0"
                      class="wf-muted-empty wf-muted-empty--compact"
                    >
                      {{ t('workflows.runMeta.noLogs') }}
                    </p>
                    <ul v-else class="wf-log-list">
                      <li
                        v-for="(entry, idx) in inspectedRun.logs"
                        :key="idx"
                        class="wf-log-item"
                      >
                        <span class="wf-log-time">{{
                          formatTimestamp(entry.timestamp)
                        }}</span>
                        <span class="wf-log-lvl">[{{ entry.level }}]</span>
                        <span class="wf-log-msg">{{ entry.message }}</span>
                      </li>
                    </ul>
                  </div>
                </div>
              </template>
            </div>

            <div v-else class="wf-history-pane">
              <p v-if="historyRuns.length === 0" class="wf-muted-empty">
                {{ t('workflows.historyEmpty') }}
              </p>
              <ul v-else class="wf-history-list">
                <li v-for="run in historyRuns" :key="run.runId">
                  <button
                    type="button"
                    :class="[
                      'wf-history-row',
                      {
                        'wf-history-row--active':
                          inspectedRun?.runId === run.runId,
                      },
                    ]"
                    @click="
                      inspectedRun = run;
                      activeTab = 'output';
                    "
                  >
                    <FlBadge
                      :variant="run.status === 'SUCCEEDED' ? 'solid' : 'outline'"
                    >
                      {{ t(`workflows.statusLabels.${run.status}`) }}
                    </FlBadge>
                    <code>{{ run.runId.slice(0, 8) }}</code>
                    <span>{{
                      t(`workflows.sourceLabels.${run.triggerSource}`)
                    }}</span>
                    <span>{{ run.durationMs ?? 0 }} ms</span>
                    <span v-if="formatRunStepsSummary(run)" class="wf-history-steps">
                      {{ formatRunStepsSummary(run) }}
                    </span>
                    <span v-if="run.outputChanged" class="wf-changed-pill">
                      {{ t('workflows.runMeta.changedYes') }}
                    </span>
                    <span class="wf-history-time">{{
                      formatTimestamp(run.startedAt)
                    }}</span>
                  </button>
                </li>
              </ul>
            </div>
          </div>
        </section>
      </section>
    </div>

    <WorkflowSecretsPanel
      :open="showSecretsPanel"
      @close="showSecretsPanel = false"
      @auth-error="handleApiAuthError"
    />
  </div>
</template>

<style scoped>
.wf-workbench {
  flex: 1 1 auto;
  min-height: 0;
  height: 100%;
  display: flex;
  flex-direction: column;
  background-color: var(--fl-bg-canvas);
}

.wf-shell {
  flex: 1 1 auto;
  min-height: 0;
  display: grid;
  grid-template-columns: 328px minmax(0, 1fr);
}

/* ================= 左侧工作流列表 + 工作流配置栏 ================= */
.wf-left-rail {
  min-height: 0;
  display: flex;
  flex-direction: column;
  border-right: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  overflow: hidden;
}

.wf-rail-list-section {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  padding: var(--fl-space-3) var(--fl-space-3) var(--fl-space-3);
  border-bottom: 1px solid var(--fl-border-subtle);
}

.wf-rail-config-section {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  padding: var(--fl-space-3) var(--fl-space-3) var(--fl-space-4);
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
}

.wf-rail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
  margin-bottom: var(--fl-space-2);
}

.wf-rail-header--config {
  margin-bottom: 0;
}

.wf-rail-header__left {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.wf-rail-title {
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: var(--fl-fg-primary);
}

.wf-count-pill {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-bg-muted);
  font-size: 11px;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.wf-dsl-pill {
  flex-shrink: 0;
  padding: 1px 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-subtle);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.03em;
  color: var(--fl-fg-secondary);
}

.wf-dsl-summary {
  padding: 6px 8px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.wf-dsl-summary__hint {
  font-size: 11px;
  color: var(--fl-fg-muted);
  line-height: 1.35;
}

.wf-dsl-summary__steps {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.wf-dsl-step-chip {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  font-family: var(--fl-font-mono);
  font-size: 10.5px;
  color: var(--fl-fg-primary);
}

.wf-icon-text-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: transparent;
  color: var(--fl-fg-secondary);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.wf-icon-text-btn:hover {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-default);
}

.wf-rail-empty {
  padding: var(--fl-space-4) var(--fl-space-2);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--fl-space-2);
  font-size: 12px;
  color: var(--fl-fg-muted);
}

.wf-task-list {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 204px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-task-item {
  width: 100%;
  padding: 7px 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid transparent;
  background-color: transparent;
  display: flex;
  flex-direction: column;
  gap: 3px;
  text-align: left;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.wf-task-item:hover {
  background-color: var(--fl-bg-hover);
}

.wf-task-item--active {
  background-color: var(--fl-bg-muted);
  border-color: var(--fl-border-default);
}

.wf-task-item__row {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.wf-dot {
  width: 7px;
  height: 7px;
  border-radius: var(--fl-radius-full);
  flex-shrink: 0;
}

.wf-dot--on {
  background-color: var(--fl-fg-primary);
}

.wf-dot--off {
  background-color: var(--fl-border-default);
}

.wf-dot--pulse {
  background-color: var(--fl-fg-primary);
  box-shadow: 0 0 0 3px var(--fl-border-default);
}

.wf-task-item__name {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-mini-status {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  font-size: 10.5px;
  font-weight: 500;
}

.wf-mini-status--ok {
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
}

.wf-mini-status--dim {
  border: 1px solid var(--fl-border-default);
  color: var(--fl-fg-secondary);
}

.wf-task-item__sub {
  display: flex;
  align-items: center;
  gap: 5px;
  padding-left: 14px;
  font-size: 11px;
  color: var(--fl-fg-muted);
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
}

.wf-task-item__sub code {
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-task-item__runs {
  margin-left: auto;
  flex-shrink: 0;
}

.wf-templates-bar {
  margin-top: var(--fl-space-2);
  padding-top: var(--fl-space-2);
  border-top: 1px dashed var(--fl-border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.wf-templates-bar__label {
  font-size: 11px;
  color: var(--fl-fg-muted);
  white-space: nowrap;
}

.wf-templates-bar__chips {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.wf-chip-btn {
  padding: 2px 8px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 11px;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.wf-chip-btn:hover {
  background-color: var(--fl-bg-hover);
  border-color: var(--fl-border-default);
  color: var(--fl-fg-primary);
}

/* 左侧配置区紧凑输入密度 */
.wf-config-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.wf-config-pair {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  align-items: start;
}

.wf-config-pair--single {
  grid-template-columns: minmax(0, 1fr);
}

.wf-config-form :deep(.fl-field) {
  gap: 4px;
}

.wf-config-form :deep(.fl-field__label) {
  font-size: 11.5px;
  color: var(--fl-fg-secondary);
}

.wf-config-form :deep(.fl-input-wrap),
.wf-config-form :deep(.fl-select-trigger) {
  height: 34px;
  padding: 0 10px;
  font-size: 12.5px;
}

.wf-config-form :deep(.fl-input) {
  font-size: 12.5px;
}

.wf-config-footer {
  margin-top: 2px;
  padding-top: var(--fl-space-2);
  border-top: 1px solid var(--fl-border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
  flex-wrap: wrap;
}

.wf-config-footer__delete {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

/* ================= 居中编辑器工作区 ================= */
.wf-center-pane {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background-color: var(--fl-bg-canvas);
}

.wf-toolbar {
  flex-shrink: 0;
  min-height: 50px;
  padding: 8px var(--fl-space-4);
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  flex-wrap: wrap;
}

.wf-toolbar__identity {
  display: flex;
  align-items: center;
  gap: var(--fl-space-2);
  min-width: 0;
  flex-wrap: wrap;
}

.wf-toolbar__name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.wf-toolbar__id {
  padding: 2px 7px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  color: var(--fl-fg-secondary);
}

.wf-toolbar__hint {
  font-size: 11.5px;
  color: var(--fl-fg-muted);
}

.wf-toolbar__actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-event-drawer {
  flex-shrink: 0;
  padding: var(--fl-space-3) var(--fl-space-4);
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-2);
}

.wf-event-drawer__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.wf-event-drawer__title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.wf-event-drawer__grid {
  display: grid;
  grid-template-columns: 220px minmax(0, 1fr) auto;
  gap: var(--fl-space-3);
  align-items: end;
}

.wf-field-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.wf-field-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.wf-json-textarea {
  width: 100%;
  padding: 6px 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 12px;
  resize: vertical;
}

.wf-notice-strip {
  flex-shrink: 0;
  padding: var(--fl-space-2) var(--fl-space-4);
  border-bottom: 1px solid var(--fl-border-subtle);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.wf-alert-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  width: 100%;
}

.wf-dismiss-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: var(--fl-radius-sm);
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.7;
  cursor: pointer;
  flex-shrink: 0;
}

.wf-dismiss-btn:hover {
  opacity: 1;
  background-color: var(--fl-bg-hover);
}

.wf-editor-stage {
  flex: 1 1 auto;
  min-height: 280px;
  display: flex;
  flex-direction: column;
  position: relative;
  overflow: hidden;
  background-color: var(--fl-bg-surface);
}

.wf-diag-bar {
  flex-shrink: 0;
  padding: 6px var(--fl-space-4);
  border-top: 1px solid var(--fl-alert-error-border);
  background-color: var(--fl-alert-error-bg);
  color: var(--fl-alert-error-fg);
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 12px;
  max-height: 88px;
  overflow-y: auto;
}

.wf-diag-item {
  display: flex;
  align-items: baseline;
  gap: var(--fl-space-2);
}

/* ================= 底部控制台抽屉 ================= */
.wf-console-dock {
  flex-shrink: 0;
  border-top: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  display: flex;
  flex-direction: column;
}

.wf-console-dock__bar {
  height: 38px;
  padding: 0 var(--fl-space-4);
  border-bottom: 1px solid var(--fl-border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
}

.wf-console-dock--collapsed .wf-console-dock__bar {
  border-bottom: none;
}

.wf-tabs {
  display: flex;
  align-items: center;
  gap: 6px;
}

.wf-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 10px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid transparent;
  background-color: transparent;
  color: var(--fl-fg-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.wf-tab:hover {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.wf-tab--active {
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
}

.wf-tab--active:hover {
  background-color: var(--fl-bg-inverse-hover);
  color: var(--fl-fg-inverse);
}

.wf-console-dock__right {
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  min-width: 0;
}

.wf-inline-stats {
  display: flex;
  align-items: center;
  gap: 10px;
}

.wf-stat-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  font-size: 11.5px;
}

.wf-stat-chip em {
  font-style: normal;
  color: var(--fl-fg-muted);
}

.wf-stat-chip strong {
  font-family: var(--fl-font-mono);
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.wf-dock-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: transparent;
  color: var(--fl-fg-secondary);
  cursor: pointer;
}

.wf-dock-toggle:hover {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.wf-console-dock__body {
  height: 224px;
  overflow-y: auto;
  padding: var(--fl-space-3) var(--fl-space-4);
  background-color: var(--fl-bg-canvas);
}

.wf-muted-empty {
  font-size: 12.5px;
  color: var(--fl-fg-muted);
  padding: var(--fl-space-2) 0;
}

.wf-muted-empty--compact {
  padding: 0;
  font-size: 12px;
}

.wf-output-pane {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
}

.wf-run-meta-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--fl-space-3);
  font-size: 12px;
}

.wf-meta-pill {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
}

.wf-meta-pill em {
  font-style: normal;
  color: var(--fl-fg-muted);
}

.wf-meta-pill strong,
.wf-meta-pill code {
  color: var(--fl-fg-primary);
  font-size: 12px;
}

.wf-run-error {
  padding: var(--fl-space-2) var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-alert-error-border);
  background-color: var(--fl-alert-error-bg);
  color: var(--fl-alert-error-fg);
  font-size: 12px;
}

.wf-run-error pre {
  margin: 4px 0 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-family: var(--fl-font-mono);
}

.wf-output-columns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--fl-space-3);
}

.wf-code-block {
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  padding: var(--fl-space-2) var(--fl-space-3);
  min-height: 112px;
}

.wf-code-block__label {
  font-size: 11px;
  font-weight: 600;
  color: var(--fl-fg-muted);
  margin-bottom: 6px;
}

.wf-code-block pre {
  margin: 0;
  font-family: var(--fl-font-mono);
  font-size: 12px;
  line-height: 1.5;
  color: var(--fl-fg-primary);
  white-space: pre-wrap;
  word-break: break-word;
}

.wf-log-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-family: var(--fl-font-mono);
  font-size: 12px;
}

.wf-log-item {
  display: flex;
  align-items: baseline;
  gap: 8px;
  color: var(--fl-fg-primary);
}

.wf-log-time {
  color: var(--fl-fg-muted);
  flex-shrink: 0;
}

.wf-log-lvl {
  color: var(--fl-fg-secondary);
  font-weight: 600;
  flex-shrink: 0;
}

.wf-log-msg {
  word-break: break-word;
}

.wf-history-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.wf-history-row {
  width: 100%;
  padding: 6px var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  font-size: 12px;
  color: var(--fl-fg-primary);
  cursor: pointer;
  text-align: left;
}

.wf-history-row:hover {
  background-color: var(--fl-bg-hover);
}

.wf-history-row--active {
  border-color: var(--fl-border-strong);
  background-color: var(--fl-bg-surface);
}

.wf-changed-pill {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-default);
  font-size: 11px;
  color: var(--fl-fg-secondary);
}

.wf-history-steps {
  font-size: 11px;
  color: var(--fl-fg-muted);
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-bg-muted);
}

.wf-history-time {
  margin-left: auto;
  font-family: var(--fl-font-mono);
  color: var(--fl-fg-muted);
}

/* ================= 响应式适配 ================= */
@media (max-width: 1180px) {
  .wf-toolbar__hint,
  .wf-stat-chip--hide-sm {
    display: none;
  }
}

@media (max-width: 1024px) {
  .wf-workbench {
    height: auto;
  }

  .wf-shell {
    grid-template-columns: minmax(0, 1fr);
  }

  .wf-left-rail {
    border-right: none;
    border-bottom: 1px solid var(--fl-border-subtle);
    overflow: visible;
  }

  .wf-editor-stage {
    height: 400px;
  }

  .wf-event-drawer__grid,
  .wf-output-columns {
    grid-template-columns: minmax(0, 1fr);
  }

  .wf-console-dock__body {
    height: auto;
    max-height: 360px;
  }
}
</style>
