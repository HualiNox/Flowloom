<script setup lang="ts">
/**
 * Buildkite 风格流水线工作台视图（/workflows/:workflowId 与 /workflows/new）：
 * - 持久化流水线头部（面包屑、名称/ID、启用开关、默认设备与触发器徽标、新建运行 New Build 主按钮）；
 * - 4 大清晰标签页：
 *   1. 构建记录（Builds）：构建历史列表（BuildsListPanel）与实时 SSE 单次构建详情（BuildDetailPanel）；
 *   2. 环境变量（Variables）：工作流级普通环境变量 CRUD 与全局继承合并预览（VariablesManager）；
 *   3. 流水线脚本（Pipeline Code）：步骤大纲侧栏 + Monaco TypeScript IDE + 语法校验/保存；
 *   4. 触发与配置（Settings）：基本属性、执行设备、触发器与并发策略、危险操作区。
 */

import {
  AlertCircle,
  ArrowLeft,
  Braces,
  CheckCircle2,
  Clock,
  Code2,
  GitFork,
  History,
  Play,
  Save,
  Server,
  ShieldAlert,
  SlidersHorizontal,
  Tag,
  Trash2,
  X,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRoute, useRouter} from 'vue-router';
import {listAgents} from '@/api/agent/agentApi';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import {WORKFLOW_ERROR_CODE} from '@/api/workflow/errorCodes';
import type {
  ExecutionRun,
  OverlapPolicy,
  SaveWorkflowRequest,
  WorkflowDslMetadataDto,
  WorkflowStepSpecDto,
  WorkflowSummary,
  WorkflowTriggerDto,
  WorkflowTriggerType,
} from '@/api/workflow/types';
import {
  listEffectiveWorkflowVariables,
  listWorkflowVariables,
} from '@/api/workflow/variableApi';
import {
  cancelWorkflowRun,
  createWorkflow,
  deleteWorkflow,
  getWorkflow,
  getWorkflowRuns,
  getWorkflowRuntimeDts,
  listWorkflows,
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
import AgentTagSelector from '@/components/workflow/AgentTagSelector.vue';
import BuildDagCanvas, {type DagCanvasNode} from '@/components/workflow/BuildDagCanvas.vue';
import BuildDetailPanel from '@/components/workflow/BuildDetailPanel.vue';
import BuildsListPanel from '@/components/workflow/BuildsListPanel.vue';
import NewBuildModal, {
  type NewBuildPayload,
} from '@/components/workflow/NewBuildModal.vue';
import VariablesManager from '@/components/workflow/VariablesManager.vue';
import WorkflowScriptEditor from '@/components/workflow/WorkflowScriptEditor.vue';
import {useAgentsCache} from '@/composables/useAgentsCache';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {
  applyRuntimeDts,
  updateWorkflowEditorContext,
  type ScriptDiagnosticItem,
} from '@/utils/monacoSetup';
import type {
  WorkflowEditorTaskEntry,
  WorkflowEditorVariableEntry,
} from '@/utils/workflowContextDts';
import {
  formatTriggerLabel,
  parseWorkflowOutlineFromSource,
  WORKFLOW_TEMPLATES,
  type WorkflowTemplateKey,
} from '@/utils/workflowTemplates';

type WorkspaceTabKey = 'builds' | 'variables' | 'code' | 'settings';

const templateOrder: readonly WorkflowTemplateKey[] = [
  'basic',
  'dag',
  'polling',
  'event',
];

const {t} = useI18n();
const route = useRoute();
const router = useRouter();
const {cachedAgents, cacheAgentList} = useAgentsCache();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut, setPageTitle} = useConsoleShell();

const editorRef = ref<InstanceType<typeof WorkflowScriptEditor> | null>(null);

const loading = ref<boolean>(false);
const loadingRuns = ref<boolean>(false);
const saving = ref<boolean>(false);
const validating = ref<boolean>(false);
const deleting = ref<boolean>(false);
const confirmDelete = ref<boolean>(false);
const togglingEnabled = ref<boolean>(false);

const summary = ref<WorkflowSummary | null>(null);
const loadedWorkflowId = ref<string | null>(null);
const isNewDraft = ref<boolean>(true);
const activeTab = ref<WorkspaceTabKey>('builds');

const formId = ref<string>('');
const formName = ref<string>('');
const formRoutingMode = ref<'device' | 'tags'>('device');
const formAgentId = ref<string>('');
const formAgentTags = ref<string[]>([]);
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
const activeDslSteps = ref<string[]>([]);
const tsDiagnostics = ref<ScriptDiagnosticItem[]>([]);
const showPipelineCanvas = ref<boolean>(true);
const selectedEditorStepKey = ref<string | null>(null);

const historyRuns = ref<ExecutionRun[]>([]);
const selectedRunId = ref<string | null>(null);
const initialStepFocus = ref<number | null>(null);

const newBuildOpen = ref<boolean>(false);
const submittingBuild = ref<boolean>(false);
const newBuildError = ref<string | null>(null);
const cancellingRunId = ref<string | null>(null);
const rebuildingRunId = ref<string | null>(null);

const errorBanner = ref<string | null>(null);
const infoBanner = ref<string | null>(null);
const dtsWarning = ref<string | null>(null);

let listPollTimer: ReturnType<typeof setInterval> | null = null;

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

const defaultAgent = computed(
  () => cachedAgents.value.find((a) => a.isDefault) ?? null,
);

const agentOptions = computed<FlSelectOption[]>(() => {
  const defaultLabel = defaultAgent.value
    ? t('workflows.form.agentDefaultWithTarget', {
        target: defaultAgent.value.hostname || defaultAgent.value.id,
      })
    : t('workflows.form.agentDefaultUnset');
  const options: FlSelectOption[] = [{value: '', label: defaultLabel}];
  for (const agent of cachedAgents.value) {
    const name = agent.hostname ? `${agent.hostname} (${agent.id})` : agent.id;
    const statusTag = agent.online
      ? t('workflows.form.agentOnlineTag')
      : t('workflows.form.agentOfflineTag');
    const tags = agent.isDefault
      ? `${statusTag} / ${t('workflows.form.agentDefaultTag')}`
      : statusTag;
    options.push({
      value: agent.id,
      label: `${name} · ${tags}`,
    });
  }
  const selectedId = formAgentId.value.trim();
  if (selectedId && !cachedAgents.value.some((a) => a.id === selectedId)) {
    options.push({value: selectedId, label: selectedId});
  }
  return options;
});

const isTagRouted = computed<boolean>(
  () => formRoutingMode.value === 'tags' && formAgentTags.value.length > 0,
);

const resolvedAgentChip = computed<string>(() => {
  if (formRoutingMode.value === 'tags' && formAgentTags.value.length > 0) {
    return formAgentTags.value.join(', ');
  }
  const trimmed = formAgentId.value.trim();
  if (trimmed) {
    const matched = cachedAgents.value.find((a) => a.id === trimmed);
    return matched?.hostname || trimmed.slice(0, 10);
  }
  if (defaultAgent.value) {
    return defaultAgent.value.hostname || defaultAgent.value.id.slice(0, 10);
  }
  return t('workflows.form.agentDefaultUnset');
});

const tsErrors = computed(() =>
  tsDiagnostics.value.filter((item) => item.severity === 'error'),
);

const parsedOutline = computed(() =>
  parseWorkflowOutlineFromSource(formCode.value, activeDslSteps.value),
);

const definedStepNames = computed<string[]>(() =>
  parsedOutline.value.steps.map((s) => s.name),
);

const definedStepGraph = computed<WorkflowStepSpecDto[]>(() => {
  const fromCode = parsedOutline.value.steps.map((s) => ({
    name: s.name,
    dependsOn: s.dependsOn,
  }));
  if (fromCode.some((s) => (s.dependsOn?.length ?? 0) > 0)) {
    return fromCode;
  }
  const fromDef = summary.value?.definition.stepGraph;
  if (fromDef && fromDef.length > 0) {
    return fromDef;
  }
  return fromCode;
});

function findSingleRunLine(): number {
  const match = /\brun\s*(?:\(|:)/.exec(formCode.value);
  if (!match) {
    return 1;
  }
  return formCode.value.slice(0, match.index).split('\n').length;
}

const editorCanvasNodes = computed<DagCanvasNode[]>(() => {
  const steps = parsedOutline.value.steps;
  if (steps.length === 0) {
    return [
      {
        key: 'edit-single-run',
        stepIndex: 0,
        title: t('workflows.buildkite.singleRunNode'),
        dependsOn: [],
        sourceLine: findSingleRunLine(),
        active: selectedEditorStepKey.value === 'edit-single-run',
      },
    ];
  }
  return steps.map((s, idx) => {
    const key = `edit-${idx}-${s.name}`;
    return {
      key,
      stepIndex: idx,
      title: s.name,
      dependsOn: s.dependsOn,
      hasRetry: s.hasRetry,
      hasWhen: s.hasWhen,
      hasTimeout: s.hasTimeout,
      continueOnError: s.continueOnError,
      sourceLine: s.line,
      active: selectedEditorStepKey.value === key,
    };
  });
});

function handleEditorCanvasSelect(key: string): void {
  selectedEditorStepKey.value = key;
  const target = editorCanvasNodes.value.find((n) => n.key === key);
  if (target?.sourceLine) {
    editorRef.value?.revealLine(target.sourceLine);
  }
}

const triggerSummaryText = computed<string>(() =>
  formatTriggerLabel(buildTriggerDto(), t('workflows.triggers.MANUAL')),
);

const selectedRunFromList = computed<ExecutionRun | null>(() => {
  if (!selectedRunId.value) {
    return null;
  }
  return (
    historyRuns.value.find((r) => r.runId === selectedRunId.value) ?? null
  );
});

const hasActiveRunsInList = computed<boolean>(
  () =>
    (summary.value?.snapshot.activeRuns ?? 0) > 0 ||
    historyRuns.value.some(
      (r) => r.status === 'RUNNING' || r.status === 'PENDING',
    ),
);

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

const AGENT_ERROR_KEYS = new Set<string>([
  WORKFLOW_ERROR_CODE.DEFAULT_AGENT_NOT_CONFIGURED,
  WORKFLOW_ERROR_CODE.AGENT_NOT_FOUND,
  WORKFLOW_ERROR_CODE.AGENT_OFFLINE,
  WORKFLOW_ERROR_CODE.NO_MATCHING_AGENT,
  WORKFLOW_ERROR_CODE.AGENT_EXECUTION_DISPATCH_FAILED,
  WORKFLOW_ERROR_CODE.AGENT_DISCONNECTED,
]);

function resolveErrorText(error: unknown, fallback: string): string {
  if (error instanceof ApiRequestError) {
    if (error.code && AGENT_ERROR_KEYS.has(error.code)) {
      return t(`workflows.errors.${error.code}`);
    }
    return error.message || fallback;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return fallback;
}

function parseTabQuery(raw: unknown): WorkspaceTabKey | null {
  if (raw === 'builds' || raw === 'overview' || raw === 'runs') {
    return 'builds';
  }
  if (raw === 'variables' || raw === 'code' || raw === 'settings') {
    return raw;
  }
  return null;
}

function parseTemplateQuery(raw: unknown): WorkflowTemplateKey {
  if (raw === 'polling' || raw === 'event' || raw === 'dag' || raw === 'basic') {
    return raw;
  }
  return 'basic';
}

function applyTriggerToForm(trigger: WorkflowTriggerDto): void {
  formTriggerType.value = trigger.type;
  formEveryMs.value =
    trigger.everyMs !== null && trigger.everyMs !== undefined
      ? String(trigger.everyMs)
      : '2000';
  formCronExpression.value = trigger.cronExpression ?? '0 */5 * * * *';
  formEventType.value = trigger.eventType ?? 'device.alert';
}

function applyDslMetadataToForm(dsl: WorkflowDslMetadataDto): void {
  if (dsl.id && isNewDraft.value) {
    formId.value = dsl.id;
  }
  if (dsl.name) {
    formName.value = dsl.name;
  }
  if (dsl.agentId !== undefined && dsl.agentId !== null) {
    formRoutingMode.value = 'device';
    formAgentId.value = dsl.agentId;
    formAgentTags.value = [];
  } else if (dsl.agentTags && dsl.agentTags.length > 0) {
    formRoutingMode.value = 'tags';
    formAgentId.value = '';
    formAgentTags.value = [...dsl.agentTags];
  }
  if (dsl.trigger) {
    applyTriggerToForm(dsl.trigger);
  }
  if (dsl.overlapPolicy) {
    formOverlapPolicy.value = dsl.overlapPolicy;
  }
  if (dsl.timeoutMs !== undefined && dsl.timeoutMs !== null) {
    formTimeoutMs.value = String(dsl.timeoutMs);
  }
  if (dsl.enabled !== undefined && dsl.enabled !== null) {
    formEnabled.value = dsl.enabled;
  }
  activeDslSteps.value = dsl.steps ?? [];
}

function applySummaryToForm(item: WorkflowSummary): void {
  summary.value = item;
  loadedWorkflowId.value = item.definition.id;
  isNewDraft.value = false;
  formId.value = item.definition.id;
  formName.value = item.definition.name;
  const defAgentId = item.definition.agentId?.trim() ?? '';
  const defAgentTags = item.definition.agentTags ?? [];
  if (!defAgentId && defAgentTags.length > 0) {
    formRoutingMode.value = 'tags';
    formAgentId.value = '';
    formAgentTags.value = [...defAgentTags];
  } else {
    formRoutingMode.value = 'device';
    formAgentId.value = defAgentId;
    formAgentTags.value = [];
  }
  applyTriggerToForm(item.definition.trigger);
  formOverlapPolicy.value = item.definition.overlapPolicy;
  formTimeoutMs.value =
    item.definition.timeoutMs !== null && item.definition.timeoutMs !== undefined
      ? String(item.definition.timeoutMs)
      : '';
  formEnabled.value = item.definition.enabled;
  formCode.value = item.definition.sourceCode || item.definition.script;
  savedScript.value = item.definition.script;
  codeDirty.value = false;
  activeDslSteps.value = item.definition.steps ?? [];
  editorKey.value = `wf-${item.definition.id}-${item.definition.updatedAt ?? ''}`;
}

function applyTemplate(key: WorkflowTemplateKey): void {
  const preset = WORKFLOW_TEMPLATES[key];
  formId.value = preset.id;
  formName.value = preset.name;
  formRoutingMode.value = 'device';
  formAgentId.value = '';
  formAgentTags.value = [];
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
  activeDslSteps.value = [...preset.steps];
  editorKey.value = `tpl-${key}-${Date.now()}`;
}

function buildTriggerDto(): WorkflowTriggerDto {
  switch (formTriggerType.value) {
    case 'INTERVAL':
      return {
        type: 'INTERVAL',
        everyMs: Math.max(50, Number.parseInt(formEveryMs.value, 10) || 2000),
        initialDelayMs: 0,
      };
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
  if (editorRef.value) {
    const compiled = await editorRef.value.compileToJs();
    const errors = compiled.diagnostics.filter((d) => d.severity === 'error');
    if (errors.length > 0) {
      tsDiagnostics.value = compiled.diagnostics;
      errorBanner.value = t('workflows.tsDiagnosticsError');
      return null;
    }
    return compiled.js;
  }
  if (!codeDirty.value && savedScript.value) {
    return savedScript.value;
  }
  return formCode.value;
}

async function refreshAgentsQuietly(): Promise<void> {
  try {
    const res = await listAgents();
    cacheAgentList(res.agents);
  } catch {
    // 忽略静默拉取失败
  }
}

async function loadRuntimeDts(): Promise<void> {
  try {
    const res = await getWorkflowRuntimeDts();
    applyRuntimeDts(res.version, res.libs);
    dtsWarning.value = null;
  } catch {
    dtsWarning.value = t('workflows.dtsLoadError');
  }
}

async function refreshEditorContext(): Promise<void> {
  const workflowId = !isNewDraft.value ? loadedWorkflowId.value : null;

  const [varSettled, wfSettled] = await Promise.allSettled([
    workflowId
      ? listEffectiveWorkflowVariables(workflowId)
      : listWorkflowVariables('GLOBAL', null),
    listWorkflows(),
  ]);

  let variables: WorkflowEditorVariableEntry[] | undefined;
  if (varSettled.status === 'fulfilled') {
    if ('workflowId' in varSettled.value) {
      variables = varSettled.value.items.map((item) => ({
        name: item.name,
        value: item.value,
        scope: item.sourceScope,
        overridden: item.overridden,
        description: item.description,
      }));
    } else {
      variables = varSettled.value.items.map((item) => ({
        name: item.name,
        value: item.value,
        scope: item.scopeType,
        overridden: false,
        description: item.description,
      }));
    }
  }

  let workflows: WorkflowEditorTaskEntry[] | undefined;
  if (wfSettled.status === 'fulfilled') {
    workflows = wfSettled.value.items.map((item) => ({
      id: item.definition.id,
      name: item.definition.name,
      triggerType: item.definition.trigger.type,
    }));
  }

  updateWorkflowEditorContext({variables, workflows});
}

async function fetchRuns(
  workflowId: string,
  options: {silent?: boolean} = {},
): Promise<void> {
  if (!options.silent) {
    loadingRuns.value = true;
  }
  try {
    const [wfRes, runsRes] = await Promise.all([
      getWorkflow(workflowId),
      getWorkflowRuns(workflowId, 50),
    ]);
    summary.value = wfRes;
    historyRuns.value = runsRes.items;
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    if (!options.silent) {
      errorBanner.value = resolveErrorText(error, t('workflows.loadError'));
    }
  } finally {
    loadingRuns.value = false;
  }
}

async function loadFromRoute(): Promise<void> {
  errorBanner.value = null;
  infoBanner.value = null;
  confirmDelete.value = false;

  const isCreateRoute = route.name === ROUTE_NAMES.WORKFLOW_NEW;
  if (isCreateRoute) {
    summary.value = null;
    loadedWorkflowId.value = null;
    isNewDraft.value = true;
    historyRuns.value = [];
    selectedRunId.value = null;
    initialStepFocus.value = null;
    activeTab.value = 'code';
    applyTemplate(parseTemplateQuery(route.query.template));
    void refreshEditorContext();
    return;
  }

  const workflowId = String(route.params.workflowId ?? '').trim();
  if (!workflowId) {
    await router.replace({name: ROUTE_NAMES.WORKFLOWS});
    return;
  }

  const tabFromQuery = parseTabQuery(route.query.tab);
  const runIdFromQuery =
    typeof route.query.runId === 'string' && route.query.runId.trim()
      ? route.query.runId.trim()
      : null;
  const stepFromQuery =
    typeof route.query.step === 'string' && route.query.step.trim() !== ''
      ? Number.parseInt(route.query.step, 10)
      : null;

  activeTab.value = tabFromQuery ?? 'builds';
  selectedRunId.value = runIdFromQuery;
  initialStepFocus.value =
    stepFromQuery !== null && !Number.isNaN(stepFromQuery)
      ? stepFromQuery
      : null;

  if (loadedWorkflowId.value === workflowId && summary.value) {
    return;
  }

  loading.value = true;
  try {
    const [wfRes, runsRes] = await Promise.all([
      getWorkflow(workflowId),
      getWorkflowRuns(workflowId, 50),
    ]);
    applySummaryToForm(wfRes);
    historyRuns.value = runsRes.items;
    void refreshEditorContext();
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, t('workflows.loadError'));
  } finally {
    loading.value = false;
  }
}

function switchTab(tab: WorkspaceTabKey): void {
  activeTab.value = tab;
  if (tab === 'code') {
    void refreshEditorContext();
  }
  if (isNewDraft.value || !loadedWorkflowId.value) {
    return;
  }
  const query: Record<string, string> = {tab};
  if (tab === 'builds' && selectedRunId.value) {
    query.runId = selectedRunId.value;
  }
  void router.replace({
    name: ROUTE_NAMES.WORKFLOW_DETAIL,
    params: {workflowId: loadedWorkflowId.value},
    query,
  });
}

function selectBuild(runId: string, stepIndex?: number): void {
  activeTab.value = 'builds';
  selectedRunId.value = runId;
  initialStepFocus.value = stepIndex ?? null;
  if (!loadedWorkflowId.value) {
    return;
  }
  const query: Record<string, string> = {tab: 'builds', runId};
  if (stepIndex !== undefined) {
    query.step = String(stepIndex);
  }
  void router.replace({
    name: ROUTE_NAMES.WORKFLOW_DETAIL,
    params: {workflowId: loadedWorkflowId.value},
    query,
  });
}

function backToAllBuilds(): void {
  selectedRunId.value = null;
  initialStepFocus.value = null;
  if (!loadedWorkflowId.value) {
    return;
  }
  void router.replace({
    name: ROUTE_NAMES.WORKFLOW_DETAIL,
    params: {workflowId: loadedWorkflowId.value},
    query: {tab: 'builds'},
  });
  void fetchRuns(loadedWorkflowId.value, {silent: true});
}

function upsertRunInList(updated: ExecutionRun): void {
  const idx = historyRuns.value.findIndex((r) => r.runId === updated.runId);
  if (idx >= 0) {
    const copy = [...historyRuns.value];
    copy[idx] = updated;
    historyRuns.value = copy;
  } else {
    historyRuns.value = [...historyRuns.value, updated];
  }
}

function handleBuildFinished(finalRun: ExecutionRun): void {
  upsertRunInList(finalRun);
  if (loadedWorkflowId.value) {
    void fetchRuns(loadedWorkflowId.value, {silent: true});
  }
}

async function handleValidate(): Promise<void> {
  if (validating.value) {
    return;
  }
  validating.value = true;
  errorBanner.value = null;
  infoBanner.value = null;

  try {
    const js = await compileCurrentScript();
    if (js === null) {
      return;
    }
    const res = await validateWorkflowScript(
      js,
      `${formId.value.trim() || 'workflow'}.js`,
    );
    if (!res.valid) {
      errorBanner.value = t('workflows.validationFailed', {
        message: res.errorMessage ?? 'Invalid script',
      });
      return;
    }
    if (res.hasDsl && res.dsl) {
      applyDslMetadataToForm(res.dsl);
      infoBanner.value = t('workflows.validationDslPassed', {
        steps: res.dsl.steps?.length ?? 0,
      });
    } else {
      infoBanner.value = t('workflows.validationPassed');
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

async function handleSave(): Promise<void> {
  if (saving.value) {
    return;
  }
  saving.value = true;
  errorBanner.value = null;
  infoBanner.value = null;

  try {
    const js = await compileCurrentScript();
    if (js === null) {
      return;
    }
    const parsedTimeout = formTimeoutMs.value.trim()
      ? Number.parseInt(formTimeoutMs.value.trim(), 10)
      : null;
    const useTagQueue =
      formRoutingMode.value === 'tags' && formAgentTags.value.length > 0;
    const payload: SaveWorkflowRequest = {
      id: formId.value.trim() || undefined,
      name: formName.value.trim() || formId.value.trim() || 'Untitled Pipeline',
      script: js,
      sourceCode: formCode.value,
      agentId: useTagQueue ? null : formAgentId.value.trim() || null,
      agentTags: useTagQueue ? [...formAgentTags.value] : [],
      trigger: buildTriggerDto(),
      overlapPolicy: formOverlapPolicy.value,
      enabled: formEnabled.value,
      timeoutMs:
        parsedTimeout !== null && !Number.isNaN(parsedTimeout)
          ? parsedTimeout
          : null,
    };

    const wasNew = isNewDraft.value || !loadedWorkflowId.value;
    const saved = wasNew
      ? await createWorkflow(payload)
      : await saveWorkflow(loadedWorkflowId.value!, payload);

    applySummaryToForm(saved);
    infoBanner.value = t('workflows.saveSuccess');
    void refreshEditorContext();

    if (wasNew) {
      await router.replace({
        name: ROUTE_NAMES.WORKFLOW_DETAIL,
        params: {workflowId: saved.definition.id},
        query: {tab: 'builds'},
      });
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Save failed');
  } finally {
    saving.value = false;
  }
}

async function handleToggleEnabled(): Promise<void> {
  if (!loadedWorkflowId.value || togglingEnabled.value) {
    return;
  }
  togglingEnabled.value = true;
  errorBanner.value = null;
  try {
    const nextEnabled = !formEnabled.value;
    const updated = await setWorkflowEnabled(
      loadedWorkflowId.value,
      nextEnabled,
    );
    summary.value = updated;
    formEnabled.value = updated.definition.enabled;
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Update failed');
  } finally {
    togglingEnabled.value = false;
  }
}

function openNewBuildModal(): void {
  newBuildError.value = null;
  newBuildOpen.value = true;
  void refreshAgentsQuietly();
}

async function handleSubmitNewBuild(payload: NewBuildPayload): Promise<void> {
  if (!loadedWorkflowId.value || submittingBuild.value) {
    return;
  }
  submittingBuild.value = true;
  newBuildError.value = null;
  try {
    const run = await runWorkflow(loadedWorkflowId.value, {
      async: true,
      message: payload.message,
      agentId: payload.agentId,
      agentTags: payload.agentTags,
      bindings: payload.bindings,
      env: payload.env,
    });
    newBuildOpen.value = false;
    upsertRunInList(run);
    selectBuild(run.runId);
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    newBuildError.value = resolveErrorText(error, 'Failed to start build');
  } finally {
    submittingBuild.value = false;
  }
}

async function handleRebuild(sourceRun: ExecutionRun): Promise<void> {
  if (!loadedWorkflowId.value || rebuildingRunId.value) {
    return;
  }
  rebuildingRunId.value = sourceRun.runId;
  errorBanner.value = null;
  try {
    const useSourceTags =
      sourceRun.agentTags && sourceRun.agentTags.length > 0;
    const run = await runWorkflow(loadedWorkflowId.value, {
      async: true,
      message: sourceRun.message ?? undefined,
      agentId: useSourceTags ? undefined : (sourceRun.agentId ?? undefined),
      agentTags: useSourceTags ? [...sourceRun.agentTags!] : undefined,
    });
    upsertRunInList(run);
    selectBuild(run.runId);
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Rebuild failed');
  } finally {
    rebuildingRunId.value = null;
  }
}

async function handleCancelRun(runId: string): Promise<void> {
  if (cancellingRunId.value) {
    return;
  }
  cancellingRunId.value = runId;
  errorBanner.value = null;
  try {
    await cancelWorkflowRun(runId);
    if (loadedWorkflowId.value) {
      await fetchRuns(loadedWorkflowId.value, {silent: true});
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Cancel failed');
  } finally {
    cancellingRunId.value = null;
  }
}

async function handleDelete(): Promise<void> {
  if (!loadedWorkflowId.value || deleting.value) {
    return;
  }
  deleting.value = true;
  errorBanner.value = null;
  try {
    await deleteWorkflow(loadedWorkflowId.value);
    await router.replace({name: ROUTE_NAMES.WORKFLOWS});
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Delete failed');
  } finally {
    deleting.value = false;
  }
}

function handleCodeChange(next: string): void {
  formCode.value = next;
  codeDirty.value = true;
}

watch(
  () => [route.name, route.params.workflowId, route.query.tab, route.query.runId],
  () => {
    void loadFromRoute();
  },
  {immediate: true},
);

onMounted(() => {
  void loadRuntimeDts();
  void refreshAgentsQuietly();
  // 仅在处于构建列表页且存在运行中任务时轻量刷新列表（构建详情页已完全走 SSE 零轮询）
  listPollTimer = setInterval(() => {
    if (
      loadedWorkflowId.value &&
      activeTab.value === 'builds' &&
      !selectedRunId.value &&
      hasActiveRunsInList.value
    ) {
      void fetchRuns(loadedWorkflowId.value, {silent: true});
    }
  }, 3000);
});

onUnmounted(() => {
  if (listPollTimer !== null) {
    clearInterval(listPollTimer);
    listPollTimer = null;
  }
  updateWorkflowEditorContext({variables: [], workflows: []});
});
</script>

<template>
  <div class="bk-workspace">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        v-if="!isNewDraft"
        variant="primary"
        size="sm"
        :disabled="loggingOut || !formEnabled"
        @click="openNewBuildModal"
      >
        <Play :size="13" aria-hidden="true" />
        <span>{{ t('workflows.buildkite.newBuildAction') }}</span>
      </FlButton>

      <FlButton
        v-if="isNewDraft || activeTab === 'code' || activeTab === 'settings' || codeDirty"
        :variant="isNewDraft ? 'primary' : 'secondary'"
        size="sm"
        :loading="saving"
        :disabled="loggingOut"
        @click="handleSave"
      >
        <Save v-if="!saving" :size="13" aria-hidden="true" />
        <span>{{ t('workflows.actions.save') }}</span>
      </FlButton>
    </Teleport>

    <!-- 持久化流水线头部与标签页栏 -->
    <header class="bk-pipe-header">
      <div class="bk-pipe-header__top">
        <div class="bk-pipe-header__left">
          <button
            type="button"
            class="bk-breadcrumb-back"
            @click="router.push({name: ROUTE_NAMES.WORKFLOWS})"
          >
            <ArrowLeft :size="14" aria-hidden="true" />
            <span>{{ t('workflows.detail.backToList') }}</span>
          </button>
          <span class="bk-breadcrumb-sep">/</span>
          <h1 class="bk-pipe-header__title">
            {{
              formName.trim() ||
              (isNewDraft ? t('workflows.newAction') : loadedWorkflowId)
            }}
          </h1>
          <code v-if="!isNewDraft && loadedWorkflowId" class="bk-id-pill">
            {{ loadedWorkflowId }}
          </code>
          <span v-if="codeDirty" class="bk-unsaved-pill">
            {{ t('workflows.unsavedTag') }}
          </span>
        </div>

        <div class="bk-pipe-header__meta">
          <span
            class="bk-header-chip"
            :class="{'bk-header-chip--queue': isTagRouted}"
          >
            <Tag v-if="isTagRouted" :size="12" aria-hidden="true" />
            <Server v-else :size="12" aria-hidden="true" />
            <span class="bk-mono">{{ resolvedAgentChip }}</span>
          </span>

          <span class="bk-header-chip">
            <Clock :size="12" aria-hidden="true" />
            <span>{{ triggerSummaryText }}</span>
          </span>

          <button
            v-if="!isNewDraft"
            type="button"
            class="bk-enable-toggle"
            :class="
              formEnabled
                ? 'bk-enable-toggle--on'
                : 'bk-enable-toggle--off'
            "
            :disabled="togglingEnabled"
            @click="handleToggleEnabled"
          >
            <span class="bk-enable-toggle__dot" aria-hidden="true" />
            <span>
              {{
                formEnabled
                  ? t('workflows.enabledTag')
                  : t('workflows.pausedTag')
              }}
            </span>
          </button>
        </div>
      </div>

      <nav class="bk-tabs" role="tablist">
        <button
          v-if="!isNewDraft"
          type="button"
          role="tab"
          :aria-selected="activeTab === 'builds'"
          class="bk-tab"
          :class="{'bk-tab--active': activeTab === 'builds'}"
          @click="switchTab('builds')"
        >
          <History :size="14" aria-hidden="true" />
          <span>{{ t('workflows.buildkite.tabs.builds') }}</span>
          <span class="bk-tab__count">{{ summary?.snapshot.totalRuns ?? historyRuns.length }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'variables'"
          class="bk-tab"
          :class="{'bk-tab--active': activeTab === 'variables'}"
          @click="switchTab('variables')"
        >
          <Braces :size="14" aria-hidden="true" />
          <span>{{ t('workflows.buildkite.tabs.variables') }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'code'"
          class="bk-tab"
          :class="{'bk-tab--active': activeTab === 'code'}"
          @click="switchTab('code')"
        >
          <Code2 :size="14" aria-hidden="true" />
          <span>{{ t('workflows.buildkite.tabs.code') }}</span>
          <span v-if="tsErrors.length > 0" class="bk-tab__err">
            {{ tsErrors.length }}
          </span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'settings'"
          class="bk-tab"
          :class="{'bk-tab--active': activeTab === 'settings'}"
          @click="switchTab('settings')"
        >
          <SlidersHorizontal :size="14" aria-hidden="true" />
          <span>{{ t('workflows.buildkite.tabs.settings') }}</span>
        </button>
      </nav>
    </header>

    <!-- 提示条区域 -->
    <div v-if="errorBanner || infoBanner || dtsWarning" class="bk-alerts">
      <FlAlert v-if="errorBanner" variant="error">
        <div class="bk-alert-row">
          <span>{{ errorBanner }}</span>
          <button
            type="button"
            class="bk-icon-btn"
            @click="errorBanner = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>

      <FlAlert v-if="infoBanner" variant="success">
        <div class="bk-alert-row">
          <span>{{ infoBanner }}</span>
          <button
            type="button"
            class="bk-icon-btn"
            @click="infoBanner = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>

      <FlAlert v-if="dtsWarning" variant="info">
        <div class="bk-alert-row">
          <span>{{ dtsWarning }}</span>
          <button
            type="button"
            class="bk-icon-btn"
            @click="dtsWarning = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>
    </div>

    <!-- 主内容区域 -->
    <div class="bk-body">
      <!-- Tab 1: 构建记录与实时构建详情 -->
      <section v-if="activeTab === 'builds' && !isNewDraft" class="bk-page-pad">
        <BuildDetailPanel
          v-if="selectedRunId"
          :run-id="selectedRunId"
          :initial-run="selectedRunFromList"
          :defined-steps="definedStepNames"
          :step-graph="definedStepGraph"
          :step-specs="parsedOutline.steps"
          :initial-step-index="initialStepFocus"
          :cancelling="cancellingRunId === selectedRunId"
          :rebuilding="rebuildingRunId === selectedRunId"
          @back="backToAllBuilds"
          @cancel="handleCancelRun"
          @rebuild="handleRebuild"
          @run-updated="upsertRunInList"
          @run-finished="handleBuildFinished"
        />

        <BuildsListPanel
          v-else
          :runs="historyRuns"
          :loading="loadingRuns"
          :cancelling-run-id="cancellingRunId"
          :rebuilding-run-id="rebuildingRunId"
          @select-build="selectBuild"
          @new-build="openNewBuildModal"
          @refresh="loadedWorkflowId && fetchRuns(loadedWorkflowId)"
          @rebuild="handleRebuild"
          @cancel="handleCancelRun"
        />
      </section>

      <!-- Tab 2: 工作流环境变量（支持全局继承预览） -->
      <section v-if="activeTab === 'variables'" class="bk-page-pad">
        <VariablesManager
          scope-type="WORKFLOW"
          :scope-id="isNewDraft ? null : loadedWorkflowId"
          @changed="refreshEditorContext"
        />
      </section>

      <!-- Tab 3: 流水线脚本编辑器（使用 v-show 保持 Monaco 实例存活） -->
      <section v-show="activeTab === 'code'" class="bk-code-shell">
        <aside class="bk-code-sidebar">
          <div class="bk-side-block">
            <div class="bk-side-block__title">
              {{ t('workflows.detail.outlineSteps') }}
            </div>
            <div
              v-if="parsedOutline.steps.length === 0"
              class="bk-side-empty"
            >
              run(ctx)
            </div>
            <ol v-else class="bk-outline-list">
              <li
                v-for="(stepItem, idx) in parsedOutline.steps"
                :key="`${idx}-${stepItem.name}`"
                class="bk-outline-item bk-outline-item--clickable"
                @click="editorRef?.revealLine(stepItem.line)"
              >
                <span class="bk-outline-idx">{{ idx + 1 }}</span>
                <div class="bk-outline-body">
                  <span class="bk-outline-name">{{ stepItem.name }}</span>
                  <span
                    v-if="stepItem.dependsOn.length > 0"
                    class="bk-outline-deps"
                  >
                    ← {{ stepItem.dependsOn.join(', ') }}
                  </span>
                </div>
              </li>
            </ol>
          </div>

          <div class="bk-side-block">
            <div class="bk-side-block__title">
              {{ t('workflows.templatesTitle') }}
            </div>
            <div class="bk-side-tpls">
              <button
                v-for="tplKey in templateOrder"
                :key="tplKey"
                type="button"
                class="bk-side-tpl-btn"
                @click="applyTemplate(tplKey)"
              >
                {{ t(`workflows.templates.${tplKey}`) }}
              </button>
            </div>
          </div>

          <div class="bk-side-block">
            <div class="bk-side-block__title">
              {{ t('workflows.detail.diagnosticsTitle') }}
            </div>
            <div v-if="tsErrors.length === 0" class="bk-diag-ok">
              <CheckCircle2 :size="13" aria-hidden="true" />
              <span>{{ t('workflows.detail.diagnosticsClean') }}</span>
            </div>
            <ul v-else class="bk-diag-list">
              <li
                v-for="(diag, idx) in tsErrors.slice(0, 6)"
                :key="idx"
                class="bk-diag-item"
              >
                <AlertCircle :size="12" aria-hidden="true" />
                <span>L{{ diag.line }}: {{ diag.message }}</span>
              </li>
            </ul>
          </div>
        </aside>

        <div class="bk-code-main">
          <div class="bk-code-bar">
            <button
              type="button"
              class="bk-canvas-toggle"
              :class="{'bk-canvas-toggle--active': showPipelineCanvas}"
              @click="showPipelineCanvas = !showPipelineCanvas"
            >
              <GitFork :size="13" aria-hidden="true" />
              <span>{{ t('workflows.buildkite.pipelineGraphToggle') }}</span>
            </button>

            <div class="bk-code-bar__actions">
              <FlButton
                variant="secondary"
                size="sm"
                :loading="validating"
                @click="handleValidate"
              >
                <CheckCircle2 v-if="!validating" :size="13" aria-hidden="true" />
                <span>{{ t('workflows.actions.validate') }}</span>
              </FlButton>

              <FlButton
                variant="primary"
                size="sm"
                :loading="saving"
                @click="handleSave"
              >
                <Save v-if="!saving" :size="13" aria-hidden="true" />
                <span>{{ t('workflows.actions.save') }}</span>
              </FlButton>
            </div>
          </div>

          <BuildDagCanvas
            v-if="showPipelineCanvas"
            variant="editor"
            default-mode="canvas"
            :nodes="editorCanvasNodes"
            @select="handleEditorCanvasSelect"
          />

          <div class="bk-code-editor-wrap">
            <WorkflowScriptEditor
              ref="editorRef"
              :model-value="formCode"
              :model-key="editorKey"
              borderless
              height="100%"
              @update:model-value="handleCodeChange"
              @diagnostics="(items) => (tsDiagnostics = items)"
            />
          </div>
        </div>
      </section>

      <!-- Tab 4: 触发与配置 -->
      <section v-if="activeTab === 'settings'" class="bk-page-pad bk-settings">
        <div class="bk-settings-card">
          <h2 class="bk-settings-card__title">
            {{ t('workflows.detail.settingsGeneral') }}
          </h2>

          <div class="bk-form-grid">
            <div class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.nameLabel') }}
              </label>
              <FlInput
                v-model="formName"
                :placeholder="t('workflows.form.namePlaceholder')"
              />
            </div>

            <div class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.idLabel') }}
              </label>
              <FlInput
                v-model="formId"
                :disabled="!isNewDraft"
                :placeholder="t('workflows.form.idPlaceholder')"
              />
            </div>

            <div class="bk-field bk-field--full">
              <div class="bk-field__header-row">
                <label class="bk-field__label">
                  {{ t('workflows.form.agentLabel') }}
                </label>

                <div class="bk-seg" role="tablist">
                  <button
                    type="button"
                    role="tab"
                    :aria-selected="formRoutingMode === 'device'"
                    class="bk-seg__btn"
                    :class="{'bk-seg__btn--active': formRoutingMode === 'device'}"
                    @click="formRoutingMode = 'device'"
                  >
                    <Server :size="11" aria-hidden="true" />
                    <span>{{ t('workflows.buildkite.routing.modeDevice') }}</span>
                  </button>
                  <button
                    type="button"
                    role="tab"
                    :aria-selected="formRoutingMode === 'tags'"
                    class="bk-seg__btn"
                    :class="{'bk-seg__btn--active': formRoutingMode === 'tags'}"
                    @click="formRoutingMode = 'tags'"
                  >
                    <Tag :size="11" aria-hidden="true" />
                    <span>{{ t('workflows.buildkite.routing.modeTags') }}</span>
                  </button>
                </div>
              </div>

              <FlSelect
                v-if="formRoutingMode === 'device'"
                v-model="formAgentId"
                :options="agentOptions"
              />

              <AgentTagSelector
                v-else
                v-model="formAgentTags"
                :agents="cachedAgents"
              />
            </div>
          </div>
        </div>

        <div class="bk-settings-card">
          <h2 class="bk-settings-card__title">
            {{ t('workflows.detail.settingsTrigger') }}
          </h2>

          <div class="bk-form-grid">
            <div class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.triggerTypeLabel') }}
              </label>
              <FlSelect v-model="formTriggerType" :options="triggerOptions" />
            </div>

            <div v-if="formTriggerType === 'INTERVAL'" class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.everyMsLabel') }}
              </label>
              <FlInput
                v-model="formEveryMs"
                :placeholder="t('workflows.form.everyMsPlaceholder')"
              />
            </div>

            <div v-if="formTriggerType === 'CRON'" class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.cronLabel') }}
              </label>
              <FlInput
                v-model="formCronExpression"
                :placeholder="t('workflows.form.cronPlaceholder')"
              />
            </div>

            <div v-if="formTriggerType === 'EVENT'" class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.eventTypeLabel') }}
              </label>
              <FlInput
                v-model="formEventType"
                :placeholder="t('workflows.form.eventTypePlaceholder')"
              />
            </div>

            <div class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.overlapLabel') }}
              </label>
              <FlSelect v-model="formOverlapPolicy" :options="overlapOptions" />
            </div>

            <div class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.form.timeoutLabel') }}
              </label>
              <FlInput
                v-model="formTimeoutMs"
                :placeholder="t('workflows.form.timeoutPlaceholder')"
              />
            </div>

            <div class="bk-field bk-field--full">
              <FlCheckbox
                v-model="formEnabled"
                :label="t('workflows.form.enabledLabel')"
              />
            </div>
          </div>

          <div class="bk-settings-footer">
            <FlButton
              variant="primary"
              size="sm"
              :loading="saving"
              @click="handleSave"
            >
              <Save v-if="!saving" :size="13" aria-hidden="true" />
              <span>{{ t('workflows.actions.save') }}</span>
            </FlButton>
          </div>
        </div>

        <div v-if="!isNewDraft" class="bk-settings-card bk-settings-card--danger">
          <div class="bk-danger-row">
            <div>
              <h2 class="bk-danger-title">
                <ShieldAlert :size="15" aria-hidden="true" />
                <span>{{ t('workflows.detail.deleteTitle') }}</span>
              </h2>
              <p class="bk-danger-desc">
                {{ t('workflows.detail.deleteDesc') }}
              </p>
            </div>

            <div class="bk-danger-actions">
              <FlButton
                v-if="!confirmDelete"
                variant="danger"
                size="sm"
                @click="confirmDelete = true"
              >
                <Trash2 :size="13" aria-hidden="true" />
                <span>{{ t('workflows.actions.deleteAction') }}</span>
              </FlButton>
              <template v-else>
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
                  {{ t('workflows.actions.confirmDelete') }}
                </FlButton>
              </template>
            </div>
          </div>
        </div>
      </section>
    </div>

    <NewBuildModal
      :open="newBuildOpen"
      :workflow-name="formName || loadedWorkflowId || ''"
      :default-agent-id="formRoutingMode === 'device' ? formAgentId || null : null"
      :default-agent-tags="formRoutingMode === 'tags' ? formAgentTags : []"
      :agents="cachedAgents"
      :submitting="submittingBuild"
      :error-message="newBuildError"
      @close="newBuildOpen = false"
      @submit="handleSubmitNewBuild"
    />
  </div>
</template>

<style scoped>
.bk-workspace {
  display: flex;
  flex-direction: column;
  min-height: calc(100vh - 52px);
  background: var(--fl-bg-canvas);
}

.bk-pipe-header {
  border-bottom: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
  padding: 14px 24px 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.bk-pipe-header__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.bk-pipe-header__left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-width: 0;
}

.bk-breadcrumb-back {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: none;
  background: transparent;
  padding: 2px 4px;
  border-radius: var(--fl-radius-sm);
  color: var(--fl-fg-muted);
  font-size: 0.78125rem;
  font-weight: 500;
  cursor: pointer;
}

.bk-breadcrumb-back:hover {
  background: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.bk-breadcrumb-sep {
  color: var(--fl-border-default);
}

.bk-pipe-header__title {
  margin: 0;
  font-size: 1rem;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.bk-id-pill {
  padding: 2px 7px;
  border-radius: var(--fl-radius-sm);
  background: var(--fl-bg-subtle);
  border: 1px solid var(--fl-border-subtle);
  color: var(--fl-fg-muted);
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
}

.bk-unsaved-pill {
  padding: 1px 7px;
  border-radius: var(--fl-radius-full);
  background: var(--fl-status-warn-bg);
  border: 1px solid var(--fl-status-warn-border);
  color: var(--fl-status-warn);
  font-size: 0.6875rem;
  font-weight: 500;
}

.bk-pipe-header__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.bk-header-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 0.75rem;
}

.bk-enable-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: var(--fl-radius-full);
  border: 1px solid transparent;
  font-size: 0.75rem;
  font-weight: 500;
  cursor: pointer;
}

.bk-enable-toggle--on {
  background: var(--fl-status-ok-bg);
  border-color: var(--fl-status-ok-border);
  color: var(--fl-status-ok);
}

.bk-enable-toggle--off {
  background: var(--fl-bg-subtle);
  border-color: var(--fl-border-default);
  color: var(--fl-fg-muted);
}

.bk-enable-toggle__dot {
  width: 7px;
  height: 7px;
  border-radius: var(--fl-radius-full);
  background: currentColor;
}

.bk-tabs {
  display: flex;
  align-items: center;
  gap: 4px;
}

.bk-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 14px;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--fl-fg-muted);
  font-size: 0.8125rem;
  font-weight: 500;
  cursor: pointer;
  transition:
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.bk-tab:hover {
  color: var(--fl-fg-primary);
}

.bk-tab--active {
  color: var(--fl-accent);
  border-bottom-color: var(--fl-accent);
  font-weight: 600;
}

.bk-tab__count {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
}

.bk-tab__err {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  background: var(--fl-status-error-bg);
  color: var(--fl-status-error);
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  font-weight: 600;
}

.bk-alerts {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 24px 0;
}

.bk-alert-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.bk-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 1.5rem;
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.bk-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.bk-page-pad {
  padding: 18px 24px 28px;
  max-width: 1320px;
  width: 100%;
  margin: 0 auto;
}

.bk-code-shell {
  flex: 1;
  display: grid;
  grid-template-columns: 240px minmax(0, 1fr);
  min-height: calc(100vh - 155px);
}

.bk-code-sidebar {
  border-right: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
  padding: 14px;
  display: flex;
  flex-direction: column;
  gap: 18px;
  overflow: auto;
}

.bk-side-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.bk-side-block__title {
  font-size: 0.6875rem;
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.05em;
  color: var(--fl-fg-muted);
}

.bk-side-empty {
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}

.bk-outline-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.bk-outline-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 8px;
  border-radius: var(--fl-radius-sm);
  background: var(--fl-bg-subtle);
  font-size: 0.75rem;
  color: var(--fl-fg-primary);
}

.bk-outline-item--clickable {
  cursor: pointer;
  transition: background var(--fl-transition-fast);
}

.bk-outline-item--clickable:hover {
  background: var(--fl-bg-hover);
}

.bk-outline-idx {
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  color: var(--fl-fg-muted);
}

.bk-outline-body {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 2px;
}

.bk-outline-name {
  font-family: var(--fl-font-mono);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-outline-deps {
  font-family: var(--fl-font-mono);
  font-size: 0.65625rem;
  color: var(--fl-fg-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-side-tpls {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.bk-side-tpl-btn {
  padding: 6px 9px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 0.75rem;
  text-align: left;
  cursor: pointer;
}

.bk-side-tpl-btn:hover {
  border-color: var(--fl-accent-border);
  background: var(--fl-accent-subtle);
  color: var(--fl-accent);
}

.bk-diag-ok {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.75rem;
  color: var(--fl-status-ok);
}

.bk-diag-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.bk-diag-item {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  font-size: 0.71875rem;
  font-family: var(--fl-font-mono);
  color: var(--fl-status-error);
  line-height: 1.4;
}

.bk-code-main {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.bk-code-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 8px 16px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
}

.bk-canvas-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 0.75rem;
  font-weight: 500;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.bk-canvas-toggle:hover {
  border-color: var(--fl-border-strong);
  color: var(--fl-fg-primary);
}

.bk-canvas-toggle--active {
  border-color: var(--fl-accent-border);
  background: var(--fl-accent-subtle);
  color: var(--fl-accent);
}

.bk-code-bar__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bk-code-editor-wrap {
  flex: 1;
  min-height: 520px;
}

.bk-settings {
  display: flex;
  flex-direction: column;
  gap: 16px;
  max-width: 860px;
}

.bk-settings-card {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  box-shadow: var(--fl-shadow-card);
}

.bk-settings-card--danger {
  border-color: var(--fl-status-error-border);
}

.bk-settings-card__title {
  margin: 0;
  font-size: 0.875rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.bk-form-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.bk-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.bk-field--full {
  grid-column: 1 / -1;
}

.bk-field__label {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.bk-settings-footer {
  display: flex;
  justify-content: flex-end;
  padding-top: 8px;
  border-top: 1px solid var(--fl-border-subtle);
}

.bk-danger-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.bk-danger-title {
  margin: 0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.875rem;
  font-weight: 600;
  color: var(--fl-status-error);
}

.bk-danger-desc {
  margin: 4px 0 0;
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}

.bk-danger-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bk-mono {
  font-family: var(--fl-font-mono);
}

@media (max-width: 900px) {
  .bk-code-shell {
    grid-template-columns: 1fr;
  }

  .bk-code-sidebar {
    border-right: none;
    border-bottom: 1px solid var(--fl-border-subtle);
  }

  .bk-form-grid {
    grid-template-columns: 1fr;
  }
}
.bk-header-chip--queue {
  border-color: var(--fl-accent);
  color: var(--fl-accent);
}

.bk-field__header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.bk-seg {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-subtle);
}

.bk-seg__btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border: none;
  border-radius: calc(var(--fl-radius-sm) - 2px);
  background: transparent;
  color: var(--fl-fg-muted);
  font-size: 0.6875rem;
  font-weight: 500;
  cursor: pointer;
  transition:
    background 0.12s ease,
    color 0.12s ease;
}

.bk-seg__btn:hover {
  color: var(--fl-fg-primary);
}

.bk-seg__btn--active {
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
}
</style>
