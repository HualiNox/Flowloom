<script setup lang="ts">
/**
 * 专属工作流详情与编排视图（/workflows/:workflowId 与 /workflows/new）。
 * 顶部持久化工作流头部 + 4 大专业标签页：
 * 1. 流程拓扑（WorkflowPipelineGraph 可视化节点画布 + 单步/全量运行检视器 + 最近运行侧栏）
 * 2. 运行记录（完整历史运行列表 + 执行轨迹、返回值与日志详情）
 * 3. 代码编排（实时步骤大纲侧栏 + Monaco TypeScript IDE + 可折叠底部输出台）
 * 4. 触发与配置（结构化触发器、并发策略、超时配置与危险操作区）
 */

import {
  AlertCircle,
  ArrowLeft,
  ArrowRight,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Clock,
  Code2,
  Copy,
  GitBranch,
  History,
  KeyRound,
  Play,
  Radio,
  RefreshCw,
  Save,
  ShieldAlert,
  SlidersHorizontal,
  Square,
  Terminal,
  Trash2,
  X,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRoute, useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import type {
  ExecutionRun,
  OverlapPolicy,
  SaveWorkflowRequest,
  StepTrace,
  WorkflowDslMetadataDto,
  WorkflowSummary,
  WorkflowTriggerDto,
  WorkflowTriggerType,
} from '@/api/workflow/types';
import {
  cancelWorkflowRun,
  createWorkflow,
  deleteWorkflow,
  getWorkflow,
  getWorkflowRun,
  getWorkflowRuns,
  getWorkflowRuntimeDts,
  publishWorkflowEvent,
  runWorkflow,
  saveWorkflow,
  setWorkflowEnabled,
  validateWorkflowScript,
} from '@/api/workflow/workflowApi';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCheckbox from '@/components/base/FlCheckbox.vue';
import FlInput from '@/components/base/FlInput.vue';
import FlSelect, {type FlSelectOption} from '@/components/base/FlSelect.vue';
import WorkflowPipelineGraph from '@/components/workflow/WorkflowPipelineGraph.vue';
import WorkflowScriptEditor from '@/components/workflow/WorkflowScriptEditor.vue';
import WorkflowSecretsPanel from '@/components/workflow/WorkflowSecretsPanel.vue';
import WorkflowStepTimeline from '@/components/workflow/WorkflowStepTimeline.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {applyRuntimeDts, type ScriptDiagnosticItem} from '@/utils/monacoSetup';
import {
  formatDurationCompact,
  formatRunDateTime,
  formatRunTimestamp,
  formatTriggerLabel,
  getExecutionStatusTone,
  parseWorkflowOutlineFromSource,
  WORKFLOW_TEMPLATES,
  type WorkflowTemplateKey,
} from '@/utils/workflowTemplates';

type DetailTabKey = 'overview' | 'runs' | 'code' | 'settings';

const POLL_INTERVAL_MS = 1500;
const templateOrder: readonly WorkflowTemplateKey[] = [
  'basic',
  'polling',
  'event',
];

const {t} = useI18n();
const route = useRoute();
const router = useRouter();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut, setPageTitle} = useConsoleShell();

const editorRef = ref<InstanceType<typeof WorkflowScriptEditor> | null>(null);

const loading = ref<boolean>(false);
const saving = ref<boolean>(false);
const validating = ref<boolean>(false);
const running = ref<boolean>(false);
const cancellingRun = ref<boolean>(false);
const deleting = ref<boolean>(false);
const confirmDelete = ref<boolean>(false);
const togglingEnabled = ref<boolean>(false);
const emittingEvent = ref<boolean>(false);

const summary = ref<WorkflowSummary | null>(null);
const loadedWorkflowId = ref<string | null>(null);
const isNewDraft = ref<boolean>(true);
const activeMainTab = ref<DetailTabKey>('overview');

const formId = ref<string>('');
const formName = ref<string>('');
const formTriggerType = ref<WorkflowTriggerType>('MANUAL');
const formEveryMs = ref<string>('2000');
const formCronExpression = ref<string>('0 */5 * * * *');
const formEventType = ref<string>('device.alert');
const formOverlapPolicy = ref<OverlapPolicy>('SKIP');
const formTimeoutMs = ref<string>('');
const formEnabled = ref<boolean>(true);
const formCode = ref<string>(WORKFLOW_TEMPLATES.basic.code);
const savedScript = ref<string>('');
const codeDirty = ref<boolean>(false);
const editorKey = ref<string>('draft-init');

const activeHasDsl = ref<boolean>(true);
const activeDslSteps = ref<string[]>([]);

const tsDiagnostics = ref<ScriptDiagnosticItem[]>([]);
const historyRuns = ref<ExecutionRun[]>([]);
const inspectedRun = ref<ExecutionRun | null>(null);
const selectedStepKey = ref<string | null>(null);
const activeAsyncRunId = ref<string | null>(null);
const codeDockExpanded = ref<boolean>(false);
const copiedStepOutput = ref<boolean>(false);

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

const parsedOutline = computed(() =>
  parseWorkflowOutlineFromSource(formCode.value, activeDslSteps.value),
);

const currentTriggerDto = computed<WorkflowTriggerDto>(() => buildTriggerDto());

const triggerSummaryText = computed<string>(() =>
  formatTriggerLabel(currentTriggerDto.value, t('workflows.triggers.MANUAL')),
);

const canCancelActiveRun = computed<boolean>(() => {
  if (activeAsyncRunId.value) {
    return true;
  }
  const st = inspectedRun.value?.status;
  return st === 'RUNNING' || st === 'PENDING';
});

const selectedStepTrace = computed<StepTrace | null>(() => {
  if (!selectedStepKey.value || !inspectedRun.value) {
    return null;
  }
  const runSteps = inspectedRun.value.steps ?? [];
  const exact = runSteps.find(
    (s) => `${s.index}:${s.name}` === selectedStepKey.value,
  );
  if (exact) {
    return exact;
  }
  if (selectedStepKey.value === '0:run') {
    return {
      index: 0,
      name: 'run(ctx)',
      status:
        inspectedRun.value.status === 'SUCCEEDED'
          ? 'SUCCEEDED'
          : inspectedRun.value.status === 'RUNNING' ||
              inspectedRun.value.status === 'PENDING'
            ? 'RUNNING'
            : inspectedRun.value.status === 'CANCELLED'
              ? 'CANCELLED'
              : 'FAILED',
      startedAt: inspectedRun.value.startedAt,
      finishedAt: inspectedRun.value.finishedAt,
      durationMs: inspectedRun.value.durationMs,
      attempts: 1,
      output: inspectedRun.value.output !== undefined ? formatJsonBlock(inspectedRun.value.output) : null,
      errorMessage: inspectedRun.value.errorMessage,
    };
  }
  return null;
});

const selectedStepOutlineName = computed<string | null>(() => {
  if (!selectedStepKey.value) {
    return null;
  }
  const idx = selectedStepKey.value.indexOf(':');
  return idx >= 0 ? selectedStepKey.value.slice(idx + 1) : selectedStepKey.value;
});

const shouldPollLive = computed<boolean>(() => {
  if (activeAsyncRunId.value) {
    return true;
  }
  const snap = summary.value?.snapshot;
  const def = summary.value?.definition;
  if (!snap || !def || isNewDraft.value) {
    return false;
  }
  return (
    snap.activeRuns > 0 || (def.enabled && def.trigger.type === 'INTERVAL')
  );
});

watch(shouldPollLive, (active) => {
  if (active) {
    startLivePoll();
  } else {
    stopLivePoll();
  }
});

watch(
  () => [formName.value, isNewDraft.value],
  () => {
    setPageTitle(
      formName.value.trim() ||
        (isNewDraft.value ? t('workflows.newAction') : t('workflows.title')),
    );
  },
  {immediate: true},
);

function startLivePoll(): void {
  if (pollTimer !== null) {
    return;
  }
  pollTimer = setInterval(() => {
    void pollCurrentWorkflow();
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

function parseTabQuery(raw: unknown): DetailTabKey | null {
  if (
    raw === 'overview' ||
    raw === 'runs' ||
    raw === 'code' ||
    raw === 'settings'
  ) {
    return raw;
  }
  return null;
}

function parseTemplateQuery(raw: unknown): WorkflowTemplateKey {
  if (raw === 'polling' || raw === 'event' || raw === 'basic') {
    return raw;
  }
  return 'basic';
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
  nextSummary: WorkflowSummary,
  options: {preserveEditor?: boolean} = {},
): void {
  const def = nextSummary.definition;
  summary.value = nextSummary;
  loadedWorkflowId.value = def.id;
  isNewDraft.value = false;
  confirmDelete.value = false;

  formId.value = def.id;
  formName.value = def.name;
  applyTriggerToForm(def.trigger);
  formOverlapPolicy.value = def.overlapPolicy;
  formTimeoutMs.value = def.timeoutMs ? String(def.timeoutMs) : '';
  formEnabled.value = def.enabled;
  activeHasDsl.value = Boolean(def.hasDsl);
  activeDslSteps.value = [...(def.steps ?? [])];
  savedScript.value = def.script;

  if (!options.preserveEditor) {
    formCode.value = def.sourceCode || def.script;
    editorKey.value = def.id;
    codeDirty.value = false;
  }

  if (!inspectedRun.value && nextSummary.snapshot.lastRun) {
    inspectedRun.value = nextSummary.snapshot.lastRun;
  }
}

function initNewDraft(presetKey: WorkflowTemplateKey): void {
  const preset = WORKFLOW_TEMPLATES[presetKey];
  summary.value = null;
  loadedWorkflowId.value = null;
  isNewDraft.value = true;
  confirmDelete.value = false;
  activeAsyncRunId.value = null;
  historyRuns.value = [];
  inspectedRun.value = null;
  selectedStepKey.value = null;
  errorBanner.value = null;
  infoBanner.value = null;

  formId.value = preset.id;
  formName.value = preset.name;
  formTriggerType.value = preset.triggerType;
  formEveryMs.value = preset.everyMs ?? '2000';
  formCronExpression.value = preset.cronExpression ?? '0 */5 * * * *';
  formEventType.value = preset.eventType ?? 'device.alert';
  formOverlapPolicy.value = preset.overlapPolicy;
  formTimeoutMs.value = '';
  formEnabled.value = preset.enabled;
  formCode.value = preset.code;
  savedScript.value = '';
  codeDirty.value = true;
  activeHasDsl.value = true;
  activeDslSteps.value = [...preset.steps];
  editorKey.value = `draft-${presetKey}-${Date.now()}`;
  activeMainTab.value = parseTabQuery(route.query.tab) ?? 'code';
}

function handleCodeUpdate(nextValue: string): void {
  formCode.value = nextValue;
  codeDirty.value = true;
}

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

async function loadWorkflowDetail(
  workflowId: string,
  options: {preserveTab?: boolean} = {},
): Promise<void> {
  loading.value = true;
  errorBanner.value = null;
  selectedStepKey.value = null;

  try {
    const [wfSummary, runsRes] = await Promise.all([
      getWorkflow(workflowId),
      getWorkflowRuns(workflowId, 30),
    ]);
    historyRuns.value = [...runsRes.items].reverse();
    inspectedRun.value =
      wfSummary.snapshot.lastRun ?? historyRuns.value[0] ?? null;
    applySummaryToForm(wfSummary);
    if (!options.preserveTab) {
      activeMainTab.value = parseTabQuery(route.query.tab) ?? 'overview';
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, t('workflows.loadError'));
  } finally {
    loading.value = false;
  }
}

async function pollCurrentWorkflow(): Promise<void> {
  if (activeAsyncRunId.value) {
    try {
      const run = await getWorkflowRun(activeAsyncRunId.value);
      inspectedRun.value = run;
      if (run.status !== 'PENDING' && run.status !== 'RUNNING') {
        activeAsyncRunId.value = null;
      }
    } catch {
      activeAsyncRunId.value = null;
    }
  }

  const targetId = loadedWorkflowId.value;
  if (!targetId || isNewDraft.value) {
    return;
  }

  try {
    const [freshSummary, freshRuns] = await Promise.all([
      getWorkflow(targetId),
      getWorkflowRuns(targetId, 30),
    ]);
    summary.value = freshSummary;
    historyRuns.value = [...freshRuns.items].reverse();
    if (!activeAsyncRunId.value && freshSummary.snapshot.lastRun) {
      const currentInspected = inspectedRun.value;
      const updatedInspected = currentInspected
        ? freshRuns.items.find((r) => r.runId === currentInspected.runId)
        : undefined;
      inspectedRun.value = updatedInspected ?? freshSummary.snapshot.lastRun;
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
  if (!codeDirty.value && savedScript.value) {
    return savedScript.value;
  }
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

async function persistWorkflow(
  silentSuccess = false,
): Promise<WorkflowSummary | null> {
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

  const wasNewDraft = isNewDraft.value || !loadedWorkflowId.value;
  const saved = wasNewDraft
    ? await createWorkflow(payload)
    : await saveWorkflow(loadedWorkflowId.value!, payload);

  applySummaryToForm(saved, {preserveEditor: true});
  savedScript.value = saved.definition.script;
  codeDirty.value = false;

  if (wasNewDraft) {
    await router.replace({
      name: ROUTE_NAMES.WORKFLOW_DETAIL,
      params: {workflowId: saved.definition.id},
      query: {tab: activeMainTab.value},
    });
  }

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
      const runsRes = await getWorkflowRuns(saved.definition.id, 30);
      historyRuns.value = [...runsRes.items].reverse();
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
    selectedStepKey.value = null;
    if (activeMainTab.value === 'code') {
      codeDockExpanded.value = true;
    }

    if (run.status === 'PENDING' || run.status === 'RUNNING') {
      activeAsyncRunId.value = run.runId;
    } else {
      activeAsyncRunId.value = null;
    }

    await pollCurrentWorkflow();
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
    await pollCurrentWorkflow();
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
  if (togglingEnabled.value) {
    return;
  }
  formEnabled.value = nextValue;
  if (isNewDraft.value || !loadedWorkflowId.value) {
    return;
  }
  togglingEnabled.value = true;
  try {
    const updated = await setWorkflowEnabled(loadedWorkflowId.value, nextValue);
    summary.value = updated;
    formEnabled.value = updated.definition.enabled;
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    formEnabled.value = !nextValue;
    errorBanner.value = resolveErrorText(error, 'Failed to update status');
  } finally {
    togglingEnabled.value = false;
  }
}

async function handleDelete(): Promise<void> {
  if (isNewDraft.value || !loadedWorkflowId.value || deleting.value) {
    return;
  }
  deleting.value = true;
  errorBanner.value = null;
  infoBanner.value = null;
  try {
    await deleteWorkflow(loadedWorkflowId.value);
    await router.push({name: ROUTE_NAMES.WORKFLOWS});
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
    await pollCurrentWorkflow();
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Failed to emit event');
  } finally {
    emittingEvent.value = false;
  }
}

function selectRun(run: ExecutionRun): void {
  inspectedRun.value = run;
  selectedStepKey.value = null;
}

function formatLogsBlock(logs: ExecutionRun['logs']): string {
  return logs
    .map(
      (entry) =>
        `[${entry.level}] ${formatRunTimestamp(entry.timestamp)} ${entry.message}`,
    )
    .join('\n');
}

function formatJsonBlock(value: unknown): string {
  if (value === undefined) {
    return 'undefined';
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

async function copyStepOutput(value: unknown): Promise<void> {
  try {
    const text = typeof value === "string" ? value : formatJsonBlock(value);
    await navigator.clipboard.writeText(text);
    copiedStepOutput.value = true;
    setTimeout(() => {
      copiedStepOutput.value = false;
    }, 1500);
  } catch {
    // 忽略剪贴板权限错误
  }
}

function failedStepName(run: ExecutionRun): string | null {
  return run.steps?.find((s) => s.status === 'FAILED')?.name ?? null;
}

async function goBackToCatalog(): Promise<void> {
  await router.push({name: ROUTE_NAMES.WORKFLOWS});
}

function syncFromRoute(): void {
  if (route.name === ROUTE_NAMES.WORKFLOW_NEW) {
    initNewDraft(parseTemplateQuery(route.query.template));
    return;
  }

  const paramId =
    typeof route.params.workflowId === 'string'
      ? route.params.workflowId
      : '';
  if (!paramId) {
    void goBackToCatalog();
    return;
  }

  const queryTab = parseTabQuery(route.query.tab);
  if (loadedWorkflowId.value === paramId && !isNewDraft.value) {
    if (queryTab) {
      activeMainTab.value = queryTab;
    }
    return;
  }

  void loadWorkflowDetail(paramId);
}

watch(
  () => [route.name, route.params.workflowId, route.query.template],
  () => {
    syncFromRoute();
  },
);

onMounted(() => {
  void loadRuntimeDts();
  syncFromRoute();
});

onUnmounted(() => {
  stopLivePoll();
  setPageTitle(null);
});
</script>

<template>
  <div class="wf-detail">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="ghost"
        size="sm"
        :disabled="loggingOut"
        @click="goBackToCatalog"
      >
        <ArrowLeft :size="13" aria-hidden="true" />
        <span>{{ t('workflows.detail.backToList') }}</span>
      </FlButton>

      <FlButton
        variant="secondary"
        size="sm"
        :disabled="loggingOut"
        @click="showSecretsPanel = true"
      >
        <KeyRound :size="13" aria-hidden="true" />
        <span>{{ t('workflows.secrets.openAction') }}</span>
      </FlButton>

      <FlButton
        variant="secondary"
        size="sm"
        :disabled="loggingOut"
        @click="showEventPanel = !showEventPanel"
      >
        <Radio :size="13" aria-hidden="true" />
        <span>{{ t('workflows.emitEventToggle') }}</span>
      </FlButton>

      <FlButton
        v-if="!isNewDraft && loadedWorkflowId"
        variant="secondary"
        size="sm"
        :loading="loading"
        :disabled="loggingOut"
        @click="loadWorkflowDetail(loadedWorkflowId, {preserveTab: true})"
      >
        <RefreshCw v-if="!loading" :size="13" aria-hidden="true" />
        <span>{{ t('workflows.refreshAction') }}</span>
      </FlButton>
    </Teleport>

    <!-- 持久化工作流头部与 4 大导航标签 -->
    <header class="wf-header">
      <div class="wf-header__top">
        <div class="wf-header__identity">
          <div class="wf-header__title-row">
            <span
              :class="[
                'wf-dot',
                (summary?.snapshot.activeRuns ?? 0) > 0
                  ? 'wf-dot--info wf-dot--pulse'
                  : formEnabled
                    ? 'wf-dot--ok'
                    : 'wf-dot--neutral',
              ]"
              aria-hidden="true"
            />
            <h1 class="wf-header__name">
              {{ formName.trim() || t('workflows.newAction') }}
            </h1>
            <span v-if="isNewDraft" class="wf-tag wf-tag--warn">
              {{ t('workflows.unsavedTag') }}
            </span>
            <code v-else-if="loadedWorkflowId" class="wf-header__id">
              {{ loadedWorkflowId }}
            </code>
            <span v-if="activeHasDsl" class="wf-tag wf-tag--accent">
              {{ t('workflows.dslTag') }}
            </span>
          </div>

          <div class="wf-header__meta-row">
            <button
              type="button"
              :class="[
                'wf-state-toggle',
                formEnabled
                  ? 'wf-state-toggle--enabled'
                  : 'wf-state-toggle--paused',
              ]"
              :disabled="togglingEnabled"
              @click="handleToggleEnabled(!formEnabled)"
            >
              <span
                :class="[
                  'wf-dot',
                  formEnabled ? 'wf-dot--ok' : 'wf-dot--neutral',
                ]"
                aria-hidden="true"
              />
              <span>
                {{
                  formEnabled
                    ? t('workflows.enabledTag')
                    : t('workflows.pausedTag')
                }}
              </span>
            </button>

            <span class="wf-header__meta-chip">
              <Clock :size="12" aria-hidden="true" />
              <code>{{ triggerSummaryText }}</code>
            </span>

            <span class="wf-header__meta-chip">
              <code>{{ formOverlapPolicy }}</code>
            </span>

            <span
              v-if="(summary?.snapshot.activeRuns ?? 0) > 0"
              class="wf-tag wf-tag--info"
            >
              {{
                t('dashboard.metrics.activeRunsSuffix', {
                  count: summary?.snapshot.activeRuns ?? 0,
                })
              }}
            </span>
          </div>
        </div>

        <div class="wf-header__actions">
          <FlButton
            variant="secondary"
            size="sm"
            :loading="validating"
            :disabled="saving || running"
            @click="handleValidate"
          >
            <CheckCircle2 v-if="!validating" :size="13" aria-hidden="true" />
            <span>
              {{
                validating
                  ? t('workflows.actions.validating')
                  : t('workflows.actions.validate')
              }}
            </span>
          </FlButton>

          <FlButton
            variant="secondary"
            size="sm"
            :loading="saving"
            :disabled="running"
            @click="handleSave"
          >
            <Save v-if="!saving" :size="13" aria-hidden="true" />
            <span>
              {{
                saving
                  ? t('workflows.actions.saving')
                  : t('workflows.actions.save')
              }}
            </span>
          </FlButton>

          <FlButton
            v-if="canCancelActiveRun"
            variant="danger"
            size="sm"
            :loading="cancellingRun"
            @click="handleCancelActiveRun"
          >
            <Square v-if="!cancellingRun" :size="12" aria-hidden="true" />
            <span>{{ t('workflows.actions.cancelRun') }}</span>
          </FlButton>

          <FlButton
            variant="secondary"
            size="sm"
            :disabled="running || saving"
            @click="handleRun(true)"
          >
            <Play :size="12" aria-hidden="true" />
            <span>{{ t('workflows.actions.runAsync') }}</span>
          </FlButton>

          <FlButton
            variant="primary"
            size="sm"
            :loading="running"
            :disabled="saving"
            @click="handleRun(false)"
          >
            <Play v-if="!running" :size="12" aria-hidden="true" />
            <span>
              {{
                running
                  ? t('workflows.actions.running')
                  : t('workflows.actions.runSync')
              }}
            </span>
          </FlButton>
        </div>
      </div>

      <!-- 4 大平台级功能标签页 -->
      <nav class="wf-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          :aria-selected="activeMainTab === 'overview'"
          :class="[
            'wf-tab',
            {'wf-tab--active': activeMainTab === 'overview'},
          ]"
          @click="activeMainTab = 'overview'"
        >
          <GitBranch :size="14" aria-hidden="true" />
          <span>{{ t('workflows.detail.tabs.overview') }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeMainTab === 'runs'"
          :class="['wf-tab', {'wf-tab--active': activeMainTab === 'runs'}]"
          @click="activeMainTab = 'runs'"
        >
          <History :size="14" aria-hidden="true" />
          <span>{{ t('workflows.detail.tabs.runs') }}</span>
          <span class="wf-tab__count">{{ historyRuns.length }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeMainTab === 'code'"
          :class="['wf-tab', {'wf-tab--active': activeMainTab === 'code'}]"
          @click="activeMainTab = 'code'"
        >
          <Code2 :size="14" aria-hidden="true" />
          <span>{{ t('workflows.detail.tabs.code') }}</span>
          <span
            v-if="tsErrors.length > 0"
            class="wf-tab__badge wf-tab__badge--error"
          >
            {{ tsErrors.length }}
          </span>
          <span
            v-else-if="codeDirty"
            class="wf-tab__dot"
            :title="t('workflows.unsavedTag')"
          />
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeMainTab === 'settings'"
          :class="[
            'wf-tab',
            {'wf-tab--active': activeMainTab === 'settings'},
          ]"
          @click="activeMainTab = 'settings'"
        >
          <SlidersHorizontal :size="14" aria-hidden="true" />
          <span>{{ t('workflows.detail.tabs.settings') }}</span>
        </button>
      </nav>
    </header>

    <!-- 折叠事件总线发布栏 & 全局提示 -->
    <div
      v-if="showEventPanel || errorBanner || infoBanner || dtsWarning"
      class="wf-notices"
    >
      <section v-if="showEventPanel" class="wf-event-panel">
        <div class="wf-event-panel__head">
          <div class="wf-event-panel__title">
            <Radio :size="14" aria-hidden="true" />
            <span>{{ t('workflows.eventPanel.title') }}</span>
          </div>
          <button
            type="button"
            class="wf-icon-btn"
            :aria-label="t('workflows.closeAlert')"
            @click="showEventPanel = false"
          >
            <X :size="14" aria-hidden="true" />
          </button>
        </div>

        <div class="wf-event-panel__body">
          <FlInput
            v-model="eventInputType"
            :label="t('workflows.eventPanel.eventTypeLabel')"
            :placeholder="t('workflows.eventPanel.eventTypePlaceholder')"
          />
          <div class="wf-field-group">
            <label class="wf-field-label" for="detail-event-payload">
              {{ t('workflows.eventPanel.payloadLabel') }}
            </label>
            <textarea
              id="detail-event-payload"
              v-model="eventInputPayload"
              class="wf-textarea"
              rows="2"
              spellcheck="false"
            />
          </div>
          <FlButton
            variant="primary"
            size="sm"
            :loading="emittingEvent"
            @click="handlePublishEvent"
          >
            {{
              emittingEvent
                ? t('workflows.eventPanel.emitting')
                : t('workflows.eventPanel.emitAction')
            }}
          </FlButton>
        </div>
      </section>

      <FlAlert v-if="errorBanner" variant="error">
        <div class="wf-alert-row">
          <span>{{ errorBanner }}</span>
          <button
            type="button"
            class="wf-icon-btn"
            :aria-label="t('workflows.closeAlert')"
            @click="errorBanner = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>

      <FlAlert v-if="infoBanner" variant="success">
        <div class="wf-alert-row">
          <span>{{ infoBanner }}</span>
          <button
            type="button"
            class="wf-icon-btn"
            :aria-label="t('workflows.closeAlert')"
            @click="infoBanner = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>

      <FlAlert v-if="dtsWarning" variant="info">
        <div class="wf-alert-row">
          <span>{{ dtsWarning }}</span>
          <button
            type="button"
            class="wf-icon-btn"
            :aria-label="t('workflows.closeAlert')"
            @click="dtsWarning = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>
    </div>

    <!-- ================================================================ -->
    <!-- TAB 1: 流程拓扑（Pipeline Topology + Live Step & Run Inspector） -->
    <!-- ================================================================ -->
    <main v-show="activeMainTab === 'overview'" class="wf-tab-body wf-overview">
      <!-- 顶部运行检视上下文条 + 关键统计 -->
      <section class="wf-run-context-bar">
        <div class="wf-run-context-bar__left">
          <span class="wf-run-context-bar__label">
            {{ t('workflows.detail.inspectingRun') }}
          </span>
          <template v-if="inspectedRun">
            <span
              :class="[
                'wf-status-pill',
                `wf-status-pill--${getExecutionStatusTone(inspectedRun.status)}`,
              ]"
            >
              {{ t(`workflows.statusLabels.${inspectedRun.status}`) }}
            </span>
            <code class="wf-run-context-bar__id">
              {{ inspectedRun.runId.slice(0, 10) }}
            </code>
            <span class="wf-run-context-bar__meta">
              {{ t(`workflows.sourceLabels.${inspectedRun.triggerSource}`) }} ·
              {{ formatDurationCompact(inspectedRun.durationMs) }} ·
              {{ formatRunTimestamp(inspectedRun.startedAt) }}
            </span>
          </template>
          <span v-else class="wf-run-context-bar__meta">
            {{ t('workflows.pipeline.awaitingRun') }}
          </span>
        </div>

        <div v-if="summary" class="wf-run-context-bar__stats">
          <span class="wf-stat-chip">
            <span class="wf-stat-chip__k">{{ t('workflows.stats.total') }}</span>
            <strong class="wf-stat-chip__v">
              {{ summary.snapshot.totalRuns }}
            </strong>
          </span>
          <span class="wf-stat-chip">
            <span class="wf-stat-chip__k">
              {{ t('workflows.stats.succeeded') }}
            </span>
            <strong class="wf-stat-chip__v wf-stat-chip__v--ok">
              {{ summary.snapshot.succeededRuns }}
            </strong>
          </span>
          <span class="wf-stat-chip">
            <span class="wf-stat-chip__k">
              {{ t('workflows.stats.failed') }}
            </span>
            <strong
              :class="[
                'wf-stat-chip__v',
                {'wf-stat-chip__v--err': summary.snapshot.failedRuns > 0},
              ]"
            >
              {{ summary.snapshot.failedRuns }}
            </strong>
          </span>
          <span
            v-if="summary.snapshot.lastChangedAt"
            class="wf-stat-chip wf-stat-chip--hide-sm"
          >
            <span class="wf-stat-chip__k">
              {{ t('workflows.stats.lastChanged') }}
            </span>
            <strong class="wf-stat-chip__v">
              {{ formatRunTimestamp(summary.snapshot.lastChangedAt) }}
            </strong>
          </span>
        </div>
      </section>

      <!-- 核心：交互式流程拓扑节点图 -->
      <WorkflowPipelineGraph
        :trigger="currentTriggerDto"
        :overlap-policy="formOverlapPolicy"
        :enabled="formEnabled"
        :steps="parsedOutline.steps"
        :has-on-error="parsedOutline.hasOnError"
        :run="inspectedRun"
        :selected-step-key="selectedStepKey"
        @select-step="selectedStepKey = $event"
        @open-code="activeMainTab = 'code'"
      />

      <!-- 下半区：步骤/运行详情检视器 + 最近运行快捷切换栏 -->
      <div class="wf-overview__grid">
        <!-- 左侧主检视面板 -->
        <section class="wf-panel">
          <!-- 单步检视模式（点击拓扑节点后） -->
          <template v-if="selectedStepKey">
            <div class="wf-panel__head">
              <div class="wf-panel__title-wrap">
                <span class="wf-panel__eyebrow">
                  {{ t('workflows.detail.stepInspectorTitle') }}
                </span>
                <code class="wf-panel__mono-title">
                  {{ selectedStepOutlineName }}
                </code>
                <span
                  v-if="selectedStepTrace"
                  :class="[
                    'wf-status-pill',
                    `wf-status-pill--${
                      selectedStepTrace.status === 'SUCCEEDED'
                        ? 'ok'
                        : selectedStepTrace.status === 'FAILED'
                          ? 'error'
                          : selectedStepTrace.status === 'RUNNING'
                            ? 'info'
                            : 'neutral'
                    }`,
                  ]"
                >
                  {{
                    t(`workflows.steps.status.${selectedStepTrace.status}`)
                  }}
                </span>
              </div>

              <button
                type="button"
                class="wf-text-btn"
                @click="selectedStepKey = null"
              >
                {{ t('workflows.detail.viewFullRun') }}
              </button>
            </div>

            <div class="wf-panel__body">
              <template v-if="selectedStepTrace">
                <div class="wf-meta-strip">
                  <div class="wf-meta-kv">
                    <span>{{ t('workflows.runMeta.duration') }}</span>
                    <strong>
                      {{ formatDurationCompact(selectedStepTrace.durationMs) }}
                    </strong>
                  </div>
                  <div class="wf-meta-kv">
                    <span>{{ t('workflows.detail.attempts') }}</span>
                    <strong>{{ selectedStepTrace.attempts }}</strong>
                  </div>
                  <div class="wf-meta-kv">
                    <span>{{ t('workflows.detail.startedAt') }}</span>
                    <strong>
                      {{ formatRunTimestamp(selectedStepTrace.startedAt) }}
                    </strong>
                  </div>
                </div>

                <div
                  v-if="selectedStepTrace.errorMessage"
                  class="wf-error-block"
                >
                  <div class="wf-error-block__title">
                    <AlertCircle :size="13" aria-hidden="true" />
                    <span>{{ t('workflows.steps.errorLabel') }}</span>
                  </div>
                  <pre class="wf-error-block__pre">{{
                    selectedStepTrace.errorMessage
                  }}</pre>
                </div>

                <div
                  v-if="selectedStepTrace.status === 'SKIPPED'"
                  class="wf-muted-note"
                >
                  {{ t('workflows.steps.skippedHint') }}
                </div>

                <div v-else class="wf-code-section">
                  <div class="wf-code-section__head">
                    <span>{{ t('workflows.steps.outputLabel') }}</span>
                    <button
                      v-if="selectedStepTrace.output !== undefined && selectedStepTrace.output !== null"
                      type="button"
                      class="wf-copy-btn"
                      @click="copyStepOutput(selectedStepTrace.output)"
                    >
                      <Check
                        v-if="copiedStepOutput"
                        :size="12"
                        aria-hidden="true"
                      />
                      <Copy v-else :size="12" aria-hidden="true" />
                      <span>
                        {{
                          copiedStepOutput
                            ? t('workflows.steps.copied')
                            : t('workflows.steps.copy')
                        }}
                      </span>
                    </button>
                  </div>
                  <pre
                    v-if="selectedStepTrace.output !== undefined && selectedStepTrace.output !== null"
                    class="wf-code-box"
                  >{{ selectedStepTrace.output }}</pre>
                  <p v-else class="wf-muted-note">
                    {{ t('workflows.steps.noOutput') }}
                  </p>
                </div>
              </template>

              <div v-else class="wf-empty-inline">
                <p>{{ t('workflows.detail.stepNotExecuted') }}</p>
                <FlButton
                  variant="primary"
                  size="sm"
                  :loading="running"
                  @click="handleRun(false)"
                >
                  <Play v-if="!running" :size="12" aria-hidden="true" />
                  <span>{{ t('workflows.actions.runSync') }}</span>
                </FlButton>
              </div>
            </div>
          </template>

          <!-- 全量运行检视模式 -->
          <template v-else-if="inspectedRun">
            <div class="wf-panel__head">
              <div class="wf-panel__title-wrap">
                <h2 class="wf-panel__title">
                  {{ t('workflows.detail.runOutputTitle') }}
                </h2>
                <code class="wf-panel__sub-code">
                  {{ inspectedRun.runId.slice(0, 12) }}
                </code>
              </div>

              <span class="wf-panel__meta">
                {{ formatRunDateTime(inspectedRun.startedAt) }}
              </span>
            </div>

            <div class="wf-panel__body">
              <div v-if="inspectedRun.errorMessage" class="wf-error-block">
                <div class="wf-error-block__title">
                  <AlertCircle :size="13" aria-hidden="true" />
                  <span>{{ t('workflows.runMeta.error') }}</span>
                </div>
                <pre class="wf-error-block__pre">{{
                  inspectedRun.errorMessage
                }}</pre>
              </div>

              <WorkflowStepTimeline
                v-if="inspectedRun.steps && inspectedRun.steps.length > 0"
                :steps="inspectedRun.steps"
                :total-duration-ms="inspectedRun.durationMs"
              />

              <div class="wf-io-split">
                <div class="wf-code-section">
                  <div class="wf-code-section__head">
                    <span>{{ t('workflows.runMeta.returnValue') }}</span>
                  </div>
                  <pre class="wf-code-box">{{
                    formatJsonBlock(inspectedRun.output)
                  }}</pre>
                </div>

                <div class="wf-code-section">
                  <div class="wf-code-section__head">
                    <span>
                      {{ t('workflows.runMeta.logs') }} ({{
                        inspectedRun.logs.length
                      }})
                    </span>
                  </div>
                  <pre
                    v-if="inspectedRun.logs.length > 0"
                    class="wf-code-box"
                  >{{ formatLogsBlock(inspectedRun.logs) }}</pre>
                  <p v-else class="wf-muted-note">
                    {{ t('workflows.runMeta.noLogs') }}
                  </p>
                </div>
              </div>
            </div>
          </template>

          <!-- 从未运行空态 -->
          <template v-else>
            <div class="wf-panel__head">
              <h2 class="wf-panel__title">
                {{ t('workflows.detail.runOutputTitle') }}
              </h2>
            </div>
            <div class="wf-empty-inline">
              <p>{{ t('workflows.outputEmpty') }}</p>
              <FlButton
                variant="primary"
                size="sm"
                :loading="running"
                @click="handleRun(false)"
              >
                <Play v-if="!running" :size="12" aria-hidden="true" />
                <span>{{ t('workflows.actions.runSync') }}</span>
              </FlButton>
            </div>
          </template>
        </section>

        <!-- 右侧：最近运行列表侧栏 -->
        <aside class="wf-panel wf-recent-runs">
          <div class="wf-panel__head">
            <h2 class="wf-panel__title">
              {{ t('workflows.detail.recentRunsTitle') }}
            </h2>
            <button
              type="button"
              class="wf-text-btn"
              @click="activeMainTab = 'runs'"
            >
              <span>{{ t('workflows.detail.viewAllRuns') }}</span>
              <ArrowRight :size="12" aria-hidden="true" />
            </button>
          </div>

          <div v-if="historyRuns.length === 0" class="wf-empty-inline">
            <p>{{ t('workflows.historyEmpty') }}</p>
          </div>

          <div v-else class="wf-run-list">
            <button
              v-for="run in historyRuns.slice(0, 12)"
              :key="run.runId"
              type="button"
              :class="[
                'wf-run-row',
                {'wf-run-row--active': inspectedRun?.runId === run.runId},
              ]"
              @click="selectRun(run)"
            >
              <div class="wf-run-row__top">
                <span
                  :class="[
                    'wf-status-pill',
                    `wf-status-pill--${getExecutionStatusTone(run.status)}`,
                  ]"
                >
                  {{ t(`workflows.statusLabels.${run.status}`) }}
                </span>
                <span class="wf-run-row__dur">
                  {{ formatDurationCompact(run.durationMs) }}
                </span>
              </div>

              <div class="wf-run-row__bottom">
                <span class="wf-run-row__src">
                  {{ t(`workflows.sourceLabels.${run.triggerSource}`) }}
                </span>
                <span v-if="run.outputChanged" class="wf-micro-tag">
                  {{ t('workflows.runMeta.changedYes') }}
                </span>
                <span
                  v-if="failedStepName(run)"
                  class="wf-micro-tag wf-micro-tag--err"
                >
                  {{ failedStepName(run) }}
                </span>
                <span class="wf-run-row__time">
                  {{ formatRunTimestamp(run.startedAt) }}
                </span>
              </div>
            </button>
          </div>
        </aside>
      </div>
    </main>

    <!-- ================================================================ -->
    <!-- TAB 2: 运行记录（Full History Explorer）                          -->
    <!-- ================================================================ -->
    <main v-show="activeMainTab === 'runs'" class="wf-tab-body wf-runs-view">
      <div v-if="historyRuns.length === 0" class="wf-panel wf-empty-inline">
        <p>{{ t('workflows.historyEmpty') }}</p>
        <FlButton
          variant="primary"
          size="sm"
          :loading="running"
          @click="handleRun(false)"
        >
          <Play v-if="!running" :size="12" aria-hidden="true" />
          <span>{{ t('workflows.actions.runSync') }}</span>
        </FlButton>
      </div>

      <div v-else class="wf-runs-split">
        <section class="wf-panel wf-runs-split__list">
          <div class="wf-panel__head">
            <h2 class="wf-panel__title">
              {{ t('workflows.tabs.history', {count: historyRuns.length}) }}
            </h2>
          </div>

          <div class="wf-run-list">
            <button
              v-for="run in historyRuns"
              :key="run.runId"
              type="button"
              :class="[
                'wf-run-row',
                {'wf-run-row--active': inspectedRun?.runId === run.runId},
              ]"
              @click="selectRun(run)"
            >
              <div class="wf-run-row__top">
                <span
                  :class="[
                    'wf-status-pill',
                    `wf-status-pill--${getExecutionStatusTone(run.status)}`,
                  ]"
                >
                  {{ t(`workflows.statusLabels.${run.status}`) }}
                </span>
                <code class="wf-run-row__id">{{ run.runId.slice(0, 8) }}</code>
                <span class="wf-run-row__dur">
                  {{ formatDurationCompact(run.durationMs) }}
                </span>
              </div>

              <div class="wf-run-row__bottom">
                <span class="wf-run-row__src">
                  {{ t(`workflows.sourceLabels.${run.triggerSource}`) }}
                </span>
                <span
                  v-if="run.steps && run.steps.length > 0"
                  class="wf-micro-tag"
                >
                  {{
                    t('workflows.steps.summaryCount', {count: run.steps.length})
                  }}
                </span>
                <span v-if="run.outputChanged" class="wf-micro-tag">
                  {{ t('workflows.runMeta.changedYes') }}
                </span>
                <span class="wf-run-row__time">
                  {{ formatRunTimestamp(run.startedAt) }}
                </span>
              </div>
            </button>
          </div>
        </section>

        <section v-if="inspectedRun" class="wf-panel wf-runs-split__detail">
          <div class="wf-panel__head">
            <div class="wf-panel__title-wrap">
              <span
                :class="[
                  'wf-status-pill',
                  `wf-status-pill--${getExecutionStatusTone(inspectedRun.status)}`,
                ]"
              >
                {{ t(`workflows.statusLabels.${inspectedRun.status}`) }}
              </span>
              <code class="wf-panel__mono-title">{{ inspectedRun.runId }}</code>
            </div>

            <button
              type="button"
              class="wf-text-btn"
              @click="activeMainTab = 'overview'"
            >
              <GitBranch :size="13" aria-hidden="true" />
              <span>{{ t('workflows.detail.viewOnGraph') }}</span>
            </button>
          </div>

          <div class="wf-panel__body">
            <div class="wf-meta-strip">
              <div class="wf-meta-kv">
                <span>{{ t('workflows.runMeta.source') }}</span>
                <strong>
                  {{
                    t(`workflows.sourceLabels.${inspectedRun.triggerSource}`)
                  }}
                </strong>
              </div>
              <div class="wf-meta-kv">
                <span>{{ t('workflows.runMeta.duration') }}</span>
                <strong>
                  {{ formatDurationCompact(inspectedRun.durationMs) }}
                </strong>
              </div>
              <div class="wf-meta-kv">
                <span>{{ t('workflows.runMeta.instructions') }}</span>
                <strong>{{ inspectedRun.instructionsExecuted ?? "—" }}</strong>
              </div>
              <div class="wf-meta-kv">
                <span>{{ t('workflows.runMeta.changed') }}</span>
                <strong>
                  {{
                    inspectedRun.outputChanged
                      ? t('workflows.runMeta.changedYes')
                      : t('workflows.runMeta.changedNo')
                  }}
                </strong>
              </div>
              <div class="wf-meta-kv">
                <span>{{ t('workflows.detail.startedAt') }}</span>
                <strong>{{ formatRunDateTime(inspectedRun.startedAt) }}</strong>
              </div>
            </div>

            <div v-if="inspectedRun.errorMessage" class="wf-error-block">
              <div class="wf-error-block__title">
                <AlertCircle :size="13" aria-hidden="true" />
                <span>{{ t('workflows.runMeta.error') }}</span>
              </div>
              <pre class="wf-error-block__pre">{{
                inspectedRun.errorMessage
              }}</pre>
            </div>

            <WorkflowStepTimeline
              v-if="inspectedRun.steps && inspectedRun.steps.length > 0"
              :steps="inspectedRun.steps"
              :total-duration-ms="inspectedRun.durationMs"
            />

            <div class="wf-io-split">
              <div class="wf-code-section">
                <div class="wf-code-section__head">
                  <span>{{ t('workflows.runMeta.returnValue') }}</span>
                </div>
                <pre class="wf-code-box">{{
                  formatJsonBlock(inspectedRun.output)
                }}</pre>
              </div>

              <div class="wf-code-section">
                <div class="wf-code-section__head">
                  <span>
                    {{ t('workflows.runMeta.logs') }} ({{
                      inspectedRun.logs.length
                    }})
                  </span>
                </div>
                <pre
                  v-if="inspectedRun.logs.length > 0"
                  class="wf-code-box"
                >{{ formatLogsBlock(inspectedRun.logs) }}</pre>
                <p v-else class="wf-muted-note">
                  {{ t('workflows.runMeta.noLogs') }}
                </p>
              </div>
            </div>
          </div>
        </section>
      </div>
    </main>

    <!-- ================================================================ -->
    <!-- TAB 3: 代码编排（v-show 保持 Monaco 挂载以确保跨 Tab 转译）        -->
    <!-- ================================================================ -->
    <main v-show="activeMainTab === 'code'" class="wf-code-workspace">
      <!-- 左侧：实时流水线大纲与模板栏 -->
      <aside class="wf-outline-rail">
        <div v-if="isNewDraft" class="wf-outline-section">
          <div class="wf-outline-section__title">
            {{ t('workflows.templatesTitle') }}
          </div>
          <div class="wf-outline-templates">
            <button
              v-for="tplKey in templateOrder"
              :key="tplKey"
              type="button"
              class="wf-outline-tpl-btn"
              @click="initNewDraft(tplKey)"
            >
              {{ t(`workflows.templates.${tplKey}`) }}
            </button>
          </div>
        </div>

        <div class="wf-outline-section">
          <div class="wf-outline-section__title">
            {{ t('workflows.detail.outlineSteps') }}
            <span class="wf-outline-count">
              {{ parsedOutline.steps.length || 1 }}
            </span>
          </div>

          <div v-if="parsedOutline.steps.length > 0" class="wf-outline-steps">
            <div
              v-for="(step, idx) in parsedOutline.steps"
              :key="`${idx}-${step.name}`"
              class="wf-outline-step"
            >
              <span class="wf-outline-step__idx">
                {{ String(idx + 1).padStart(2, '0') }}
              </span>
              <div class="wf-outline-step__body">
                <span class="wf-outline-step__name">{{ step.name }}</span>
                <div
                  v-if="
                    step.hasRetry ||
                    step.hasWhen ||
                    step.hasTimeout ||
                    step.continueOnError
                  "
                  class="wf-outline-step__tags"
                >
                  <span v-if="step.hasWhen" class="wf-micro-tag">when</span>
                  <span v-if="step.hasRetry" class="wf-micro-tag">retry</span>
                  <span v-if="step.hasTimeout" class="wf-micro-tag">
                    timeout
                  </span>
                  <span v-if="step.continueOnError" class="wf-micro-tag">
                    soft-fail
                  </span>
                </div>
              </div>
            </div>
          </div>

          <div v-else class="wf-outline-step">
            <span class="wf-outline-step__idx">FN</span>
            <div class="wf-outline-step__body">
              <span class="wf-outline-step__name">run(ctx)</span>
            </div>
          </div>

          <div v-if="parsedOutline.hasOnError" class="wf-outline-onerror">
            <ShieldAlert :size="12" aria-hidden="true" />
            <span>onError(err, ctx)</span>
          </div>
        </div>

        <div class="wf-outline-section">
          <div class="wf-outline-section__title">
            {{ t('workflows.form.triggerTypeLabel') }}
          </div>
          <div class="wf-outline-kv">
            <code>{{ triggerSummaryText }}</code>
            <button
              type="button"
              class="wf-text-btn"
              @click="activeMainTab = 'settings'"
            >
              {{ t('workflows.detail.configureLink') }}
            </button>
          </div>
        </div>

        <div class="wf-outline-section wf-outline-section--grow">
          <div class="wf-outline-section__title">
            {{ t('workflows.detail.diagnosticsTitle') }}
          </div>
          <div v-if="tsErrors.length === 0" class="wf-diag-ok">
            <CheckCircle2 :size="13" aria-hidden="true" />
            <span>{{ t('workflows.detail.diagnosticsClean') }}</span>
          </div>
          <ul v-else class="wf-diag-list">
            <li
              v-for="(diag, idx) in tsErrors.slice(0, 6)"
              :key="idx"
              class="wf-diag-item"
            >
              <code>L{{ diag.line }}:{{ diag.column }}</code>
              <span>{{ diag.message }}</span>
            </li>
          </ul>
        </div>
      </aside>

      <!-- 右侧：Monaco TypeScript 编辑器 + 可折叠输出控制台 -->
      <section class="wf-editor-stage">
        <div class="wf-editor-bar">
          <div class="wf-editor-bar__left">
            <code class="wf-editor-bar__file">
              {{ formId.trim() || 'workflow' }}.ts
            </code>
            <span class="wf-editor-bar__hint">
              {{ t('workflows.editorHint') }}
            </span>
          </div>
          <div class="wf-editor-bar__right">
            <button
              type="button"
              class="wf-text-btn"
              @click="activeMainTab = 'overview'"
            >
              <GitBranch :size="13" aria-hidden="true" />
              <span>{{ t('workflows.detail.previewGraph') }}</span>
            </button>
          </div>
        </div>

        <div class="wf-editor-canvas">
          <WorkflowScriptEditor
            ref="editorRef"
            :model-value="formCode"
            :model-key="editorKey"
            height="100%"
            borderless
            @update:model-value="handleCodeUpdate"
            @diagnostics="tsDiagnostics = $event"
          />
        </div>

        <!-- 可折叠底部执行输出台 -->
        <div
          :class="['wf-code-dock', {'wf-code-dock--open': codeDockExpanded}]"
        >
          <button
            type="button"
            class="wf-code-dock__toggle"
            @click="codeDockExpanded = !codeDockExpanded"
          >
            <span class="wf-code-dock__title">
              <Terminal :size="13" aria-hidden="true" />
              <span>{{ t('workflows.tabs.output') }}</span>
              <span
                v-if="inspectedRun"
                :class="[
                  'wf-status-pill',
                  `wf-status-pill--${getExecutionStatusTone(inspectedRun.status)}`,
                ]"
              >
                {{ t(`workflows.statusLabels.${inspectedRun.status}`) }}
              </span>
              <span v-if="inspectedRun" class="wf-code-dock__dur">
                {{ formatDurationCompact(inspectedRun.durationMs) }}
              </span>
            </span>
            <ChevronDown
              v-if="codeDockExpanded"
              :size="14"
              aria-hidden="true"
            />
            <ChevronUp v-else :size="14" aria-hidden="true" />
          </button>

          <div v-if="codeDockExpanded" class="wf-code-dock__body">
            <template v-if="inspectedRun">
              <div v-if="inspectedRun.errorMessage" class="wf-error-block">
                <pre class="wf-error-block__pre">{{
                  inspectedRun.errorMessage
                }}</pre>
              </div>
              <div class="wf-io-split">
                <div class="wf-code-section">
                  <div class="wf-code-section__head">
                    <span>{{ t('workflows.runMeta.returnValue') }}</span>
                  </div>
                  <pre class="wf-code-box">{{
                    formatJsonBlock(inspectedRun.output)
                  }}</pre>
                </div>
                <div class="wf-code-section">
                  <div class="wf-code-section__head">
                    <span>
                      {{ t('workflows.runMeta.logs') }} ({{
                        inspectedRun.logs.length
                      }})
                    </span>
                  </div>
                  <pre
                    v-if="inspectedRun.logs.length > 0"
                    class="wf-code-box"
                  >{{ formatLogsBlock(inspectedRun.logs) }}</pre>
                  <p v-else class="wf-muted-note">
                    {{ t('workflows.runMeta.noLogs') }}
                  </p>
                </div>
              </div>
            </template>
            <p v-else class="wf-muted-note">
              {{ t('workflows.outputEmpty') }}
            </p>
          </div>
        </div>
      </section>
    </main>

    <!-- ================================================================ -->
    <!-- TAB 4: 触发与配置（Structured Settings + Danger Zone）            -->
    <!-- ================================================================ -->
    <main
      v-show="activeMainTab === 'settings'"
      class="wf-tab-body wf-settings-view"
    >
      <div class="wf-settings-container">
        <section class="wf-panel">
          <div class="wf-panel__head">
            <h2 class="wf-panel__title">
              {{ t('workflows.detail.settingsGeneral') }}
            </h2>
            <span v-if="activeHasDsl" class="wf-panel__meta">
              {{ t('workflows.dslSyncedHint') }}
            </span>
          </div>

          <div class="wf-panel__body wf-form-grid">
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

            <div class="wf-form-span">
              <FlCheckbox
                :model-value="formEnabled"
                :label="t('workflows.form.enabledLabel')"
                @update:model-value="handleToggleEnabled"
              />
            </div>
          </div>
        </section>

        <section class="wf-panel">
          <div class="wf-panel__head">
            <h2 class="wf-panel__title">
              {{ t('workflows.detail.settingsTrigger') }}
            </h2>
          </div>

          <div class="wf-panel__body wf-form-grid">
            <FlSelect
              v-model="formTriggerType"
              :label="t('workflows.form.triggerTypeLabel')"
              :options="triggerOptions"
            />

            <FlInput
              v-if="formTriggerType === 'INTERVAL'"
              v-model="formEveryMs"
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

            <FlSelect
              v-model="formOverlapPolicy"
              :label="t('workflows.form.overlapLabel')"
              :options="overlapOptions"
            />

            <FlInput
              v-model="formTimeoutMs"
              :label="t('workflows.form.timeoutLabel')"
              :placeholder="t('workflows.form.timeoutPlaceholder')"
            />
          </div>

          <div class="wf-panel__footer">
            <FlButton
              variant="primary"
              size="sm"
              :loading="saving"
              @click="handleSave"
            >
              <Save v-if="!saving" :size="13" aria-hidden="true" />
              <span>
                {{
                  saving
                    ? t('workflows.actions.saving')
                    : t('workflows.actions.save')
                }}
              </span>
            </FlButton>
          </div>
        </section>

        <!-- 危险操作区 -->
        <section v-if="!isNewDraft" class="wf-panel wf-panel--danger">
          <div class="wf-panel__head">
            <h2 class="wf-panel__title wf-panel__title--danger">
              {{ t('workflows.detail.dangerZone') }}
            </h2>
          </div>

          <div class="wf-panel__body wf-danger-row">
            <div>
              <div class="wf-danger-row__title">
                {{ t('workflows.detail.deleteTitle') }}
              </div>
              <p class="wf-danger-row__desc">
                {{ t('workflows.detail.deleteDesc') }}
              </p>
            </div>

            <div class="wf-danger-row__actions">
              <template v-if="confirmDelete">
                <FlButton
                  variant="secondary"
                  size="sm"
                  :disabled="deleting"
                  @click="confirmDelete = false"
                >
                  {{ t('workflows.actions.cancelDelete') }}
                </FlButton>
                <FlButton
                  variant="danger"
                  size="sm"
                  :loading="deleting"
                  @click="handleDelete"
                >
                  <Trash2 v-if="!deleting" :size="13" aria-hidden="true" />
                  <span>{{ t('workflows.actions.confirmDelete') }}</span>
                </FlButton>
              </template>
              <FlButton
                v-else
                variant="danger"
                size="sm"
                @click="confirmDelete = true"
              >
                <Trash2 :size="13" aria-hidden="true" />
                <span>{{ t('workflows.actions.deleteAction') }}</span>
              </FlButton>
            </div>
          </div>
        </section>
      </div>
    </main>

    <WorkflowSecretsPanel
      :open="showSecretsPanel"
      @close="showSecretsPanel = false"
      @auth-error="handleApiAuthError"
    />
  </div>
</template>

<style scoped>
.wf-detail {
  display: flex;
  flex-direction: column;
  min-height: calc(100vh - var(--fl-topbar-height));
  background-color: var(--fl-bg-canvas);
}

/* 顶部持久化工作流头部 */
.wf-header {
  background-color: var(--fl-bg-surface);
  border-bottom: 1px solid var(--fl-border-subtle);
  padding: 14px 20px 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wf-header__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--fl-space-4);
  flex-wrap: wrap;
}

.wf-header__identity {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.wf-header__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-header__name {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
  line-height: 1.25;
}

.wf-header__id {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  color: var(--fl-fg-secondary);
}

.wf-header__meta-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-state-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 24px;
  padding: 0 8px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color var(--fl-transition-fast);
}

.wf-state-toggle--enabled {
  border-color: var(--fl-status-ok-border);
  background-color: var(--fl-status-ok-bg);
  color: var(--fl-status-ok);
}

.wf-state-toggle--paused {
  color: var(--fl-fg-muted);
  background-color: var(--fl-bg-subtle);
}

.wf-state-toggle:hover {
  filter: brightness(0.97);
}

.wf-header__meta-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  padding: 0 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 11.5px;
}

.wf-header__meta-chip code {
  font-family: var(--fl-font-mono);
  color: var(--fl-fg-primary);
}

.wf-header__actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

/* 4 大导航标签 */
.wf-tabs {
  display: flex;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
}

.wf-tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 38px;
  padding: 0 12px;
  border: none;
  background: transparent;
  color: var(--fl-fg-secondary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: color var(--fl-transition-fast);
}

.wf-tab:hover {
  color: var(--fl-fg-primary);
}

.wf-tab--active {
  color: var(--fl-accent);
}

.wf-tab--active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 2px;
  background-color: var(--fl-accent);
}

.wf-tab__count {
  padding: 0 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-secondary);
  font-family: var(--fl-font-mono);
  font-size: 11px;
  line-height: 18px;
}

.wf-tab--active .wf-tab__count {
  background-color: var(--fl-accent-subtle);
  color: var(--fl-accent);
}

.wf-tab__badge {
  padding: 0 5px;
  border-radius: var(--fl-radius-full);
  font-family: var(--fl-font-mono);
  font-size: 10.5px;
  font-weight: 700;
  line-height: 16px;
}

.wf-tab__badge--error {
  background-color: var(--fl-status-error);
  color: #ffffff;
}

.wf-tab__dot {
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-status-warn);
}

/* 通用徽章与状态点 */
.wf-dot {
  width: 8px;
  height: 8px;
  border-radius: var(--fl-radius-full);
  flex-shrink: 0;
}

.wf-dot--ok {
  background-color: var(--fl-status-ok);
}

.wf-dot--info {
  background-color: var(--fl-status-info);
}

.wf-dot--neutral {
  background-color: var(--fl-status-neutral);
}

.wf-dot--pulse {
  box-shadow: 0 0 0 3px var(--fl-status-info-bg);
}

.wf-tag {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  font-size: 10.5px;
  font-weight: 700;
  line-height: 16px;
  border: 1px solid transparent;
}

.wf-tag--accent {
  background-color: var(--fl-accent-subtle);
  border-color: var(--fl-accent-border);
  color: var(--fl-accent);
  font-family: var(--fl-font-mono);
}

.wf-tag--warn {
  background-color: var(--fl-status-warn-bg);
  border-color: var(--fl-status-warn-border);
  color: var(--fl-status-warn);
}

.wf-tag--info {
  background-color: var(--fl-status-info-bg);
  border-color: var(--fl-status-info-border);
  color: var(--fl-status-info);
}

.wf-status-pill {
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: var(--fl-radius-sm);
  font-size: 11px;
  font-weight: 700;
  line-height: 17px;
  border: 1px solid transparent;
}

.wf-status-pill--ok {
  background-color: var(--fl-status-ok-bg);
  border-color: var(--fl-status-ok-border);
  color: var(--fl-status-ok);
}

.wf-status-pill--info {
  background-color: var(--fl-status-info-bg);
  border-color: var(--fl-status-info-border);
  color: var(--fl-status-info);
}

.wf-status-pill--error {
  background-color: var(--fl-status-error-bg);
  border-color: var(--fl-status-error-border);
  color: var(--fl-status-error);
}

.wf-status-pill--neutral {
  background-color: var(--fl-bg-muted);
  border-color: var(--fl-border-subtle);
  color: var(--fl-fg-secondary);
}

/* 通知与事件抽屉区 */
.wf-notices {
  padding: 12px 20px 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-event-panel {
  border: 1px solid var(--fl-border-default);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-card);
  overflow: hidden;
}

.wf-event-panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.wf-event-panel__title {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.wf-event-panel__body {
  padding: 12px 14px;
  display: grid;
  grid-template-columns: 240px 1fr auto;
  gap: 12px;
  align-items: end;
}

.wf-field-group {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.wf-field-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--fl-fg-secondary);
}

.wf-textarea {
  width: 100%;
  padding: 7px 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 12px;
  line-height: 1.45;
  resize: vertical;
}

.wf-textarea:focus {
  outline: none;
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.wf-alert-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.wf-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border: none;
  border-radius: var(--fl-radius-sm);
  background: transparent;
  color: inherit;
  cursor: pointer;
  opacity: 0.75;
}

.wf-icon-btn:hover {
  opacity: 1;
  background-color: var(--fl-bg-hover);
}

/* 通用 Tab 容器与面板骨架 */
.wf-tab-body {
  padding: 16px 20px 28px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  flex: 1 1 auto;
}

.wf-panel {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-card);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.wf-panel--danger {
  border-color: var(--fl-status-error-border);
}

.wf-panel__head {
  padding: 10px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.wf-panel__title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.wf-panel__title {
  font-size: 13px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-panel__title--danger {
  color: var(--fl-status-error);
}

.wf-panel__eyebrow {
  font-size: 11px;
  font-weight: 700;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  color: var(--fl-fg-muted);
}

.wf-panel__mono-title {
  font-family: var(--fl-font-mono);
  font-size: 13px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-panel__sub-code {
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  color: var(--fl-fg-muted);
}

.wf-panel__meta {
  font-size: 11.5px;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

.wf-panel__body {
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wf-panel__footer {
  padding: 10px 14px;
  border-top: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  justify-content: flex-end;
}

.wf-text-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: none;
  background: transparent;
  color: var(--fl-accent);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 6px;
  border-radius: var(--fl-radius-sm);
}

.wf-text-btn:hover {
  background-color: var(--fl-accent-subtle);
}

/* TAB 1: 运行上下文条 + 拓扑下半区 */
.wf-run-context-bar {
  padding: 10px 14px;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.wf-run-context-bar__left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-run-context-bar__label {
  font-size: 12px;
  font-weight: 700;
  color: var(--fl-fg-secondary);
}

.wf-run-context-bar__id {
  font-family: var(--fl-font-mono);
  font-size: 12px;
  color: var(--fl-fg-primary);
}

.wf-run-context-bar__meta {
  font-size: 12px;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

.wf-run-context-bar__stats {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-stat-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
  padding: 2px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-size: 11.5px;
}

.wf-stat-chip__k {
  color: var(--fl-fg-muted);
}

.wf-stat-chip__v {
  font-family: var(--fl-font-mono);
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-stat-chip__v--ok {
  color: var(--fl-status-ok);
}

.wf-stat-chip__v--err {
  color: var(--fl-status-error);
}

.wf-overview__grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 310px;
  gap: 14px;
  align-items: start;
}

/* 元数据条 & 代码块 */
.wf-meta-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px 20px;
  padding: 9px 12px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.wf-meta-kv {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.wf-meta-kv strong {
  font-family: var(--fl-font-mono);
  font-size: 12.5px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-error-block {
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-status-error-border);
  background-color: var(--fl-status-error-bg);
  overflow: hidden;
}

.wf-error-block__title {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--fl-status-error);
  border-bottom: 1px solid var(--fl-status-error-border);
}

.wf-error-block__pre {
  margin: 0;
  padding: 9px 10px;
  font-family: var(--fl-font-mono);
  font-size: 12px;
  color: var(--fl-status-error);
  white-space: pre-wrap;
  word-break: break-word;
}

.wf-io-split {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.wf-code-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.wf-code-section__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--fl-fg-secondary);
}

.wf-code-box {
  margin: 0;
  padding: 10px 12px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 12px;
  line-height: 1.5;
  max-height: 280px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
}

.wf-copy-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
}

.wf-copy-btn:hover {
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-strong);
}

.wf-muted-note {
  font-size: 12.5px;
  color: var(--fl-fg-muted);
}

.wf-empty-inline {
  padding: 28px 18px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  gap: 10px;
  color: var(--fl-fg-muted);
  font-size: 13px;
}

/* 运行记录列表项 */
.wf-run-list {
  display: flex;
  flex-direction: column;
}

.wf-run-row {
  padding: 10px 14px;
  border: none;
  border-bottom: 1px solid var(--fl-border-subtle);
  background: transparent;
  text-align: left;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: background-color var(--fl-transition-fast);
}

.wf-run-row:last-child {
  border-bottom: none;
}

.wf-run-row:hover {
  background-color: var(--fl-bg-hover);
}

.wf-run-row--active {
  background-color: var(--fl-accent-subtle);
  box-shadow: inset 3px 0 0 var(--fl-accent);
}

.wf-run-row__top {
  display: flex;
  align-items: center;
  gap: 7px;
}

.wf-run-row__id {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.wf-run-row__dur {
  margin-left: auto;
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  font-variant-numeric: tabular-nums;
}

.wf-run-row__bottom {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--fl-fg-muted);
}

.wf-run-row__time {
  margin-left: auto;
  font-family: var(--fl-font-mono);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.wf-micro-tag {
  padding: 0 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 600;
  line-height: 16px;
}

.wf-micro-tag--err {
  border-color: var(--fl-status-error-border);
  background-color: var(--fl-status-error-bg);
  color: var(--fl-status-error);
}

/* TAB 2: 运行历史分栏 */
.wf-runs-split {
  display: grid;
  grid-template-columns: 330px minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}

.wf-runs-split__list {
  max-height: calc(100vh - 210px);
  overflow-y: auto;
}

/* TAB 3: 代码编排全高工作区 */
.wf-code-workspace {
  flex: 1 1 auto;
  display: grid;
  grid-template-columns: 244px minmax(0, 1fr);
  height: calc(100vh - 156px);
  min-height: 540px;
  border-top: none;
}

.wf-outline-rail {
  border-right: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  overflow-y: auto;
  display: flex;
  flex-direction: column;
}

.wf-outline-section {
  padding: 12px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-outline-section--grow {
  border-bottom: none;
  flex: 1 1 auto;
}

.wf-outline-section__title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: var(--fl-fg-muted);
}

.wf-outline-count {
  font-family: var(--fl-font-mono);
  color: var(--fl-fg-secondary);
}

.wf-outline-templates {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.wf-outline-tpl-btn {
  padding: 3px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
}

.wf-outline-tpl-btn:hover {
  border-color: var(--fl-accent);
  color: var(--fl-accent);
  background-color: var(--fl-accent-subtle);
}

.wf-outline-steps {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.wf-outline-step {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 7px 8px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.wf-outline-step__idx {
  padding: 1px 5px;
  border-radius: var(--fl-radius-sm);
  background-color: var(--fl-bg-surface);
  border: 1px solid var(--fl-border-subtle);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 700;
  color: var(--fl-fg-secondary);
  flex-shrink: 0;
}

.wf-outline-step__body {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.wf-outline-step__name {
  font-family: var(--fl-font-mono);
  font-size: 12px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-outline-step__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 3px;
}

.wf-outline-onerror {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-status-warn-border);
  background-color: var(--fl-status-warn-bg);
  color: var(--fl-status-warn);
  font-family: var(--fl-font-mono);
  font-size: 11px;
  font-weight: 600;
}

.wf-outline-kv {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.wf-outline-kv code {
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-diag-ok {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-status-ok);
}

.wf-diag-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.wf-diag-item {
  padding: 6px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-status-error-border);
  background-color: var(--fl-status-error-bg);
  color: var(--fl-status-error);
  font-size: 11.5px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.wf-diag-item code {
  font-family: var(--fl-font-mono);
  font-weight: 700;
}

.wf-editor-stage {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background-color: var(--fl-bg-surface);
}

.wf-editor-bar {
  padding: 7px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.wf-editor-bar__left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.wf-editor-bar__file {
  font-family: var(--fl-font-mono);
  font-size: 12px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-editor-bar__hint {
  font-size: 11.5px;
  color: var(--fl-fg-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-editor-canvas {
  flex: 1 1 auto;
  min-height: 0;
}

.wf-code-dock {
  border-top: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  display: flex;
  flex-direction: column;
}

.wf-code-dock__toggle {
  height: 34px;
  padding: 0 14px;
  border: none;
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  display: flex;
  align-items: center;
  justify-content: space-between;
  cursor: pointer;
}

.wf-code-dock__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  font-weight: 700;
}

.wf-code-dock__dur {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.wf-code-dock__body {
  padding: 12px 14px;
  max-height: 240px;
  overflow-y: auto;
  border-top: 1px solid var(--fl-border-subtle);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

/* TAB 4: 触发与配置 */
.wf-settings-container {
  width: 100%;
  max-width: 780px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.wf-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.wf-form-span {
  grid-column: 1 / -1;
}

.wf-danger-row {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.wf-danger-row__title {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-danger-row__desc {
  margin-top: 2px;
  font-size: 12.5px;
  color: var(--fl-fg-muted);
}

.wf-danger-row__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

@media (max-width: 1024px) {
  .wf-overview__grid,
  .wf-runs-split,
  .wf-code-workspace {
    grid-template-columns: 1fr;
    height: auto;
  }

  .wf-outline-rail {
    border-right: none;
    border-bottom: 1px solid var(--fl-border-subtle);
  }

  .wf-editor-canvas {
    height: 460px;
  }

  .wf-io-split,
  .wf-event-panel__body {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 680px) {
  .wf-form-grid {
    grid-template-columns: 1fr;
  }

  .wf-stat-chip--hide-sm {
    display: none;
  }
}
</style>
