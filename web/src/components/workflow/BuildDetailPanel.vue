<script setup lang="ts">
/**
 * Buildkite 风格单次构建详情视图（Build Detail Panel）：
 * - 顶部 Build Header Card：左侧状态色条、#runNumber、构建备注、实时 SSE 徽标、Rebuild / Cancel / 返回按钮与元信息栏；
 * - 中部横向交互式 Step Canvas Strip：点击任意步骤胶囊自动展开并平滑滚动至对应步骤日志；
 * - 主体步骤日志手风琴堆栈（BuildStepLogPanel）：通过 SSE 实时接收 `snapshot` / `step` / `log` / `done` 事件零轮询渲染，失败与运行中步骤自动展开；
 * - 底部可选展示工作流结构化返回值（JSON）。
 */

import {
  AlertTriangle,
  ArrowLeft,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock,
  Copy,
  Loader2,
  Play,
  Radio,
  RotateCcw,
  Server,
  Slash,
  Square,
  Tag,
  Terminal,
  XCircle,
} from '@lucide/vue';
import {computed, nextTick, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {
  ExecutionRun,
  StepLogChunk,
  StepStatus,
  StepTrace,
} from '@/api/workflow/types';
import {
  getWorkflowRun,
  getWorkflowRunLogs,
  subscribeWorkflowRunStream,
} from '@/api/workflow/workflowApi';
import FlButton from '@/components/base/FlButton.vue';
import BuildStepLogPanel from '@/components/workflow/BuildStepLogPanel.vue';
import {
  formatDurationCompact,
  formatRunDateTime,
} from '@/utils/workflowTemplates';

interface Props {
  runId: string;
  initialRun?: ExecutionRun | null;
  definedSteps?: string[];
  cancelling?: boolean;
  rebuilding?: boolean;
  initialStepIndex?: number | null;
}

const props = withDefaults(defineProps<Props>(), {
  initialRun: null,
  definedSteps: () => [],
  cancelling: false,
  rebuilding: false,
  initialStepIndex: null,
});

const emit = defineEmits<{
  back: [];
  cancel: [runId: string];
  rebuild: [run: ExecutionRun];
  runUpdated: [run: ExecutionRun];
  runFinished: [run: ExecutionRun];
}>();

const {t} = useI18n();

const run = ref<ExecutionRun | null>(props.initialRun);
const logChunks = ref<StepLogChunk[]>([]);
const sseConnected = ref<boolean>(false);
const loading = ref<boolean>(false);
const expandedKeys = ref<Record<string, boolean>>({});
const outputExpanded = ref<boolean>(false);
const copiedOutput = ref<boolean>(false);
const nowMs = ref<number>(Date.now());

const stepDomRefs = new Map<string, HTMLElement>();

let unsubscribeSse: (() => void) | null = null;
let tickerTimer: ReturnType<typeof setInterval> | null = null;
let lastSeenSeq = 0;

const isActive = computed<boolean>(() => {
  const st = run.value?.status;
  return st === 'RUNNING' || st === 'PENDING';
});

const buildTone = computed<'ok' | 'info' | 'error' | 'neutral'>(() => {
  switch (run.value?.status) {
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
});

const buildTitle = computed<string>(() => {
  const msg = run.value?.message?.trim();
  if (msg) {
    return msg;
  }
  const source = run.value?.triggerSource ?? 'MANUAL';
  return t('workflows.buildkite.defaultBuildMessage', {
    source: t(`workflows.sourceLabels.${source}`),
  });
});

const agentLabel = computed<string>(() => {
  const host = run.value?.agentHostname?.trim();
  const id = run.value?.agentId?.trim();
  if (host && id) {
    return `${host} (${id.slice(0, 8)})`;
  }
  return host || id || '—';
});

const totalDurationText = computed<string>(() => {
  if (!run.value) {
    return '—';
  }
  if (run.value.durationMs !== null && run.value.durationMs !== undefined) {
    return formatDurationCompact(run.value.durationMs);
  }
  if (isActive.value) {
    const start = Date.parse(run.value.startedAt);
    if (!Number.isNaN(start)) {
      return formatDurationCompact(Math.max(0, nowMs.value - start));
    }
  }
  return '—';
});

interface DisplayStepGroup {
  key: string;
  stepIndex: number | null;
  title: string;
  trace: StepTrace | null;
  chunks: StepLogChunk[];
}

const stepGroups = computed<DisplayStepGroup[]>(() => {
  const traces = run.value?.steps ?? [];
  const traceByIdx = new Map<number, StepTrace>();
  for (const tr of traces) {
    traceByIdx.set(tr.index, tr);
  }

  const chunksByStep = new Map<number | null, StepLogChunk[]>();
  for (const chunk of logChunks.value) {
    const k = chunk.stepIndex ?? null;
    let list = chunksByStep.get(k);
    if (!list) {
      list = [];
      chunksByStep.set(k, list);
    }
    list.push(chunk);
  }

  const indices = new Set<number>();
  for (const tr of traces) {
    indices.add(tr.index);
  }
  for (const k of chunksByStep.keys()) {
    if (k !== null) {
      indices.add(k);
    }
  }
  // 静态声明但尚未开始的步骤也先显示占位胶囊
  if (props.definedSteps.length > 0 && indices.size < props.definedSteps.length) {
    for (let i = 0; i < props.definedSteps.length; i += 1) {
      indices.add(i);
    }
  }

  const sortedIndices = [...indices].sort((a, b) => a - b);
  const groups: DisplayStepGroup[] = [];

  const unscoped = chunksByStep.get(null);
  if (unscoped && unscoped.length > 0) {
    groups.push({
      key: 'unscoped',
      stepIndex: null,
      title: t('workflows.buildkite.workflowLifecycleStep'),
      trace: null,
      chunks: unscoped,
    });
  }

  for (const idx of sortedIndices) {
    const trace = traceByIdx.get(idx) ?? null;
    const title = trace?.name || props.definedSteps[idx] || `step-${idx + 1}`;
    groups.push({
      key: `step-${idx}`,
      stepIndex: idx,
      title,
      trace,
      chunks: chunksByStep.get(idx) ?? [],
    });
  }

  // 兜底：单函数运行且尚未收到 step 帧或日志时
  if (groups.length === 0 && run.value) {
    groups.push({
      key: 'step-0',
      stepIndex: 0,
      title: 'run',
      trace: null,
      chunks: [],
    });
  }

  return groups;
});

const stepSummaryText = computed<string>(() => {
  const traces = run.value?.steps ?? [];
  if (traces.length === 0) {
    return '';
  }
  const okCount = traces.filter((s) => s.status === 'SUCCEEDED').length;
  return t('workflows.buildkite.stepsPassedSummary', {
    passed: okCount,
    total: traces.length,
  });
});

const formattedOutput = computed<string | null>(() => {
  if (!run.value || run.value.output === undefined || run.value.output === null) {
    return null;
  }
  if (typeof run.value.output === 'string') {
    return run.value.output;
  }
  try {
    return JSON.stringify(run.value.output, null, 2);
  } catch {
    return String(run.value.output);
  }
});

function setStepEl(key: string, el: unknown): void {
  if (el instanceof HTMLElement) {
    stepDomRefs.set(key, el);
  } else {
    stepDomRefs.delete(key);
  }
}

function isStepExpanded(key: string): boolean {
  return Boolean(expandedKeys.value[key]);
}

function toggleStep(key: string): void {
  expandedKeys.value = {
    ...expandedKeys.value,
    [key]: !expandedKeys.value[key],
  };
}

function expandAll(): void {
  const next: Record<string, boolean> = {};
  for (const g of stepGroups.value) {
    next[g.key] = true;
  }
  expandedKeys.value = next;
}

function collapseAll(): void {
  expandedKeys.value = {};
}

async function focusStep(key: string): Promise<void> {
  expandedKeys.value = {
    ...expandedKeys.value,
    [key]: true,
  };
  await nextTick();
  const el = stepDomRefs.get(key);
  el?.scrollIntoView({behavior: 'smooth', block: 'start'});
}

function applyAutoExpandRules(targetRun: ExecutionRun | null): void {
  if (!targetRun) {
    return;
  }
  const next = {...expandedKeys.value};
  if (props.initialStepIndex !== null && props.initialStepIndex !== undefined) {
    next[`step-${props.initialStepIndex}`] = true;
  }
  const traces = targetRun.steps ?? [];
  let hasExplicitFocus = Object.values(next).some(Boolean);
  for (const tr of traces) {
    if (tr.status === 'FAILED' || tr.status === 'RUNNING') {
      next[`step-${tr.index}`] = true;
      hasExplicitFocus = true;
    }
  }
  if (!hasExplicitFocus && traces.length === 1) {
    next[`step-${traces[0]!.index}`] = true;
  }
  expandedKeys.value = next;
}

function stepPillTone(
  status?: StepStatus | null,
): 'ok' | 'error' | 'info' | 'neutral' {
  switch (status) {
    case 'SUCCEEDED':
      return 'ok';
    case 'FAILED':
      return 'error';
    case 'RUNNING':
      return 'info';
    default:
      return 'neutral';
  }
}

function appendChunkDedup(chunk: StepLogChunk): void {
  if (chunk.seq <= lastSeenSeq) {
    return;
  }
  lastSeenSeq = chunk.seq;
  logChunks.value = [...logChunks.value, chunk];
}

function stopStream(): void {
  if (unsubscribeSse) {
    unsubscribeSse();
    unsubscribeSse = null;
  }
  sseConnected.value = false;
}

function syncTicker(): void {
  if (isActive.value) {
    if (tickerTimer === null) {
      nowMs.value = Date.now();
      tickerTimer = setInterval(() => {
        nowMs.value = Date.now();
      }, 250);
    }
  } else if (tickerTimer !== null) {
    clearInterval(tickerTimer);
    tickerTimer = null;
  }
}

watch(isActive, () => syncTicker(), {immediate: true});

async function connectToRun(targetRunId: string): Promise<void> {
  stopStream();
  lastSeenSeq = 0;
  logChunks.value = [];
  expandedKeys.value =
    props.initialStepIndex !== null && props.initialStepIndex !== undefined
      ? {[`step-${props.initialStepIndex}`]: true}
      : {};
  outputExpanded.value = false;
  loading.value = !props.initialRun || props.initialRun.runId !== targetRunId;
  if (props.initialRun && props.initialRun.runId === targetRunId) {
    run.value = props.initialRun;
  }

  unsubscribeSse = subscribeWorkflowRunStream(targetRunId, {
    onOpen: () => {
      sseConnected.value = true;
    },
    onSnapshot: (payload) => {
      loading.value = false;
      run.value = payload.run;
      const sorted = [...(payload.logs ?? [])].sort((a, b) => a.seq - b.seq);
      logChunks.value = sorted;
      lastSeenSeq = sorted.length > 0 ? sorted[sorted.length - 1]!.seq : 0;
      applyAutoExpandRules(payload.run);
      emit('runUpdated', payload.run);
    },
    onStep: (updatedRun) => {
      run.value = updatedRun;
      applyAutoExpandRules(updatedRun);
      emit('runUpdated', updatedRun);
    },
    onLog: (chunk) => {
      appendChunkDedup(chunk);
    },
    onDone: (finalRun) => {
      loading.value = false;
      sseConnected.value = false;
      run.value = finalRun;
      applyAutoExpandRules(finalRun);
      emit('runFinished', finalRun);
    },
    onError: async () => {
      sseConnected.value = false;
      // 若浏览器 SSE 连接中断，降级拉取一次最新状态和增量日志避免白屏
      try {
        const [latestRun, logsRes] = await Promise.all([
          getWorkflowRun(targetRunId),
          getWorkflowRunLogs(targetRunId, {afterSeq: lastSeenSeq}),
        ]);
        loading.value = false;
        run.value = latestRun;
        for (const ch of logsRes.chunks) {
          appendChunkDedup(ch);
        }
        applyAutoExpandRules(latestRun);
        if (
          latestRun.status !== 'RUNNING' &&
          latestRun.status !== 'PENDING'
        ) {
          stopStream();
          emit('runFinished', latestRun);
        }
      } catch {
        loading.value = false;
      }
    },
  });
}

watch(
  () => props.runId,
  (id) => {
    if (id) {
      void connectToRun(id);
    }
  },
  {immediate: true},
);

async function copyBuildOutput(): Promise<void> {
  if (!formattedOutput.value) {
    return;
  }
  try {
    await navigator.clipboard.writeText(formattedOutput.value);
    copiedOutput.value = true;
    setTimeout(() => {
      copiedOutput.value = false;
    }, 1500);
  } catch {
    // ignore
  }
}

onUnmounted(() => {
  stopStream();
  if (tickerTimer !== null) {
    clearInterval(tickerTimer);
    tickerTimer = null;
  }
});
</script>

<template>
  <div class="bk-build-detail">
    <!-- 顶部构建头部卡片 -->
    <header class="bk-build-header" :class="`bk-build-header--${buildTone}`">
      <div class="bk-build-header__top">
        <div class="bk-build-header__title-group">
          <button
            type="button"
            class="bk-back-btn"
            @click="emit('back')"
          >
            <ArrowLeft :size="14" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.allBuilds') }}</span>
          </button>

          <span class="bk-build-number">
            #{{ run?.runNumber || '—' }}
          </span>

          <h2 class="bk-build-message">{{ buildTitle }}</h2>

          <span
            v-if="run"
            class="bk-status-pill"
            :class="`bk-status-pill--${buildTone}`"
          >
            <Loader2
              v-if="isActive"
              :size="12"
              class="bk-spin"
              aria-hidden="true"
            />
            <CheckCircle2
              v-else-if="run.status === 'SUCCEEDED'"
              :size="12"
              aria-hidden="true"
            />
            <XCircle
              v-else-if="run.status === 'FAILED' || run.status === 'TIMEOUT'"
              :size="12"
              aria-hidden="true"
            />
            <Square v-else :size="11" aria-hidden="true" />
            <span>{{ t(`workflows.statusLabels.${run.status}`) }}</span>
          </span>

          <span v-if="sseConnected && isActive" class="bk-live-badge">
            <Radio :size="11" aria-hidden="true" />
            <span>LIVE</span>
          </span>
        </div>

        <div class="bk-build-header__actions">
          <FlButton
            v-if="isActive && run"
            variant="danger"
            size="sm"
            :loading="cancelling"
            @click="emit('cancel', run.runId)"
          >
            <Square v-if="!cancelling" :size="12" aria-hidden="true" />
            <span>{{ t('workflows.actions.cancelRun') }}</span>
          </FlButton>

          <FlButton
            v-if="run"
            variant="secondary"
            size="sm"
            :loading="rebuilding"
            @click="emit('rebuild', run)"
          >
            <RotateCcw v-if="!rebuilding" :size="13" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.rebuildAction') }}</span>
          </FlButton>
        </div>
      </div>

      <div v-if="run" class="bk-build-meta">
        <span class="bk-build-meta__item">
          <Server :size="12" aria-hidden="true" />
          <span class="bk-build-meta__label">{{ t('workflows.runMeta.agent') }}:</span>
          <span class="bk-build-meta__val bk-mono">{{ agentLabel }}</span>
        </span>

        <span
          v-if="run.agentTags && run.agentTags.length > 0"
          class="bk-build-meta__item bk-build-meta__item--queue"
        >
          <Tag :size="12" aria-hidden="true" />
          <span class="bk-build-meta__label">
            {{ t('workflows.buildkite.routing.queueLabel') }}:
          </span>
          <span class="bk-build-meta__val bk-mono">
            {{ run.agentTags.join(', ') }}
          </span>
        </span>

        <span class="bk-build-meta__item">
          <Play :size="12" aria-hidden="true" />
          <span class="bk-build-meta__label">{{ t('workflows.runMeta.source') }}:</span>
          <span class="bk-build-meta__val">
            {{ t(`workflows.sourceLabels.${run.triggerSource}`) }}
          </span>
        </span>

        <span class="bk-build-meta__item">
          <Clock :size="12" aria-hidden="true" />
          <span class="bk-build-meta__label">{{ t('workflows.runMeta.duration') }}:</span>
          <span class="bk-build-meta__val bk-mono">{{ totalDurationText }}</span>
        </span>

        <span class="bk-build-meta__item">
          <span class="bk-build-meta__label">{{ t('workflows.detail.startedAt') }}:</span>
          <span class="bk-build-meta__val">
            {{ formatRunDateTime(run.startedAt) }}
          </span>
        </span>

        <span v-if="stepSummaryText" class="bk-build-meta__item">
          <span class="bk-build-meta__val">{{ stepSummaryText }}</span>
        </span>
      </div>
    </header>

    <!-- 顶部交互式步骤画布条（Buildkite Step Bar） -->
    <section
      v-if="stepGroups.length > 0"
      class="bk-step-canvas"
      :aria-label="t('workflows.buildkite.stepCanvasAria')"
    >
      <div class="bk-step-canvas__track">
        <template v-for="(group, idx) in stepGroups" :key="group.key">
          <span v-if="idx > 0" class="bk-step-connector" aria-hidden="true" />
          <button
            type="button"
            class="bk-step-pill"
            :class="[
              `bk-step-pill--${stepPillTone(group.trace?.status)}`,
              {'bk-step-pill--active': isStepExpanded(group.key)},
            ]"
            @click="focusStep(group.key)"
          >
            <Loader2
              v-if="group.trace?.status === 'RUNNING'"
              :size="13"
              class="bk-spin"
              aria-hidden="true"
            />
            <CheckCircle2
              v-else-if="group.trace?.status === 'SUCCEEDED'"
              :size="13"
              aria-hidden="true"
            />
            <XCircle
              v-else-if="group.trace?.status === 'FAILED'"
              :size="13"
              aria-hidden="true"
            />
            <Slash
              v-else-if="group.trace?.status === 'SKIPPED'"
              :size="12"
              aria-hidden="true"
            />
            <Clock v-else :size="12" aria-hidden="true" />

            <span class="bk-step-pill__name">{{ group.title }}</span>
            <span
              v-if="group.trace?.durationMs !== null && group.trace?.durationMs !== undefined"
              class="bk-step-pill__dur"
            >
              {{ formatDurationCompact(group.trace.durationMs) }}
            </span>
          </button>
        </template>
      </div>

      <div class="bk-step-canvas__controls">
        <button type="button" class="bk-link-btn" @click="expandAll">
          {{ t('workflows.buildkite.expandAll') }}
        </button>
        <span class="bk-sep">·</span>
        <button type="button" class="bk-link-btn" @click="collapseAll">
          {{ t('workflows.buildkite.collapseAll') }}
        </button>
      </div>
    </section>

    <!-- 运行级错误横幅 -->
    <div
      v-if="run?.errorMessage"
      class="bk-error-banner"
      role="alert"
    >
      <AlertTriangle :size="15" class="bk-error-banner__icon" aria-hidden="true" />
      <div class="bk-error-banner__body">
        <div class="bk-error-banner__head">
          <span>{{ t('workflows.runMeta.error') }}</span>
          <code v-if="run.errorCode" class="bk-error-code">{{ run.errorCode }}</code>
        </div>
        <p class="bk-error-banner__msg">{{ run.errorMessage }}</p>
      </div>
    </div>

    <!-- 步骤日志手风琴堆栈 -->
    <div v-if="loading && !run" class="bk-loading-box">
      <Loader2 :size="16" class="bk-spin" aria-hidden="true" />
      <span>{{ t('workflows.buildkite.loadingBuild') }}</span>
    </div>

    <div v-else class="bk-step-stack">
      <div
        v-for="group in stepGroups"
        :key="group.key"
        :ref="(el) => setStepEl(group.key, el)"
      >
        <BuildStepLogPanel
          :step-index="group.stepIndex"
          :title="group.title"
          :trace="group.trace"
          :chunks="group.chunks"
          :expanded="isStepExpanded(group.key)"
          :is-live="sseConnected && isActive"
          :now-ms="nowMs"
          @toggle="toggleStep(group.key)"
        />
      </div>
    </div>

    <!-- 工作流返回值 JSON 折叠面板 -->
    <section v-if="formattedOutput" class="bk-output-card">
      <button
        type="button"
        class="bk-output-card__header"
        @click="outputExpanded = !outputExpanded"
      >
        <span class="bk-output-card__left">
          <ChevronDown v-if="outputExpanded" :size="14" aria-hidden="true" />
          <ChevronRight v-else :size="14" aria-hidden="true" />
          <Terminal :size="13" aria-hidden="true" />
          <span>{{ t('workflows.runMeta.returnValue') }}</span>
          <span v-if="run?.outputChanged" class="bk-changed-pill">
            {{ t('workflows.runMeta.changed') }}
          </span>
        </span>
        <span
          class="bk-output-copy"
          role="button"
          tabindex="0"
          @click.stop="copyBuildOutput"
        >
          <Check v-if="copiedOutput" :size="12" aria-hidden="true" />
          <Copy v-else :size="12" aria-hidden="true" />
          <span>
            {{
              copiedOutput
                ? t('workflows.steps.copied')
                : t('workflows.steps.copy')
            }}
          </span>
        </span>
      </button>
      <pre v-if="outputExpanded" class="bk-output-card__body">{{ formattedOutput }}</pre>
    </section>
  </div>
</template>

<style scoped>
.bk-build-detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.bk-build-header {
  border: 1px solid var(--fl-border-subtle);
  border-left-width: 4px;
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  padding: 14px 18px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  box-shadow: var(--fl-shadow-card);
}

.bk-build-header--ok {
  border-left-color: var(--fl-status-ok);
}

.bk-build-header--error {
  border-left-color: var(--fl-status-error);
}

.bk-build-header--info {
  border-left-color: var(--fl-status-info);
}

.bk-build-header--neutral {
  border-left-color: var(--fl-status-neutral);
}

.bk-build-header__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.bk-build-header__title-group {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  min-width: 0;
}

.bk-back-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.bk-back-btn:hover {
  background: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.bk-build-number {
  font-family: var(--fl-font-mono);
  font-size: 15px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.bk-build-message {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.bk-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: var(--fl-radius-full);
  font-size: 12px;
  font-weight: 600;
  border: 1px solid transparent;
}

.bk-status-pill--ok {
  background: var(--fl-status-ok-bg);
  color: var(--fl-status-ok);
  border-color: var(--fl-status-ok-border);
}

.bk-status-pill--error {
  background: var(--fl-status-error-bg);
  color: var(--fl-status-error);
  border-color: var(--fl-status-error-border);
}

.bk-status-pill--info {
  background: var(--fl-status-info-bg);
  color: var(--fl-status-info);
  border-color: var(--fl-status-info-border);
}

.bk-status-pill--neutral {
  background: var(--fl-bg-subtle);
  color: var(--fl-status-neutral);
  border-color: var(--fl-border-subtle);
}

.bk-live-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: var(--fl-radius-full);
  background: var(--fl-accent-subtle);
  border: 1px solid var(--fl-accent-border);
  color: var(--fl-accent);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.05em;
}

.bk-build-header__actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bk-build-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 16px;
  padding-top: 8px;
  border-top: 1px solid var(--fl-border-subtle);
  font-size: 12px;
  color: var(--fl-fg-secondary);
}

.bk-build-meta__item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.bk-build-meta__label {
  color: var(--fl-fg-muted);
}

.bk-build-meta__val {
  color: var(--fl-fg-primary);
  font-weight: 500;
}

.bk-mono {
  font-family: var(--fl-font-mono);
  font-variant-numeric: tabular-nums;
}

.bk-step-canvas {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
}

.bk-step-canvas__track {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.bk-step-connector {
  width: 16px;
  height: 1.5px;
  background: var(--fl-border-default);
}

.bk-step-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background var(--fl-transition-fast);
}

.bk-step-pill:hover {
  background: var(--fl-bg-hover);
}

.bk-step-pill--ok {
  border-color: var(--fl-status-ok-border);
  background: var(--fl-status-ok-bg);
  color: var(--fl-status-ok);
}

.bk-step-pill--error {
  border-color: var(--fl-status-error-border);
  background: var(--fl-status-error-bg);
  color: var(--fl-status-error);
}

.bk-step-pill--info {
  border-color: var(--fl-status-info-border);
  background: var(--fl-status-info-bg);
  color: var(--fl-status-info);
}

.bk-step-pill--active {
  box-shadow: 0 0 0 2px var(--fl-accent-border);
}

.bk-step-pill__name {
  color: var(--fl-fg-primary);
}

.bk-step-pill__dur {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-step-canvas__controls {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

.bk-link-btn {
  border: none;
  background: transparent;
  padding: 0;
  color: var(--fl-fg-muted);
  font-size: 12px;
  cursor: pointer;
}

.bk-link-btn:hover {
  color: var(--fl-accent);
}

.bk-sep {
  color: var(--fl-border-default);
}

.bk-error-banner {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-alert-error-border);
  background: var(--fl-alert-error-bg);
  color: var(--fl-alert-error-fg);
}

.bk-error-banner__icon {
  flex-shrink: 0;
  margin-top: 2px;
}

.bk-error-banner__body {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.bk-error-banner__head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  font-weight: 600;
}

.bk-error-code {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  background: rgba(220, 38, 38, 0.14);
  font-family: var(--fl-font-mono);
  font-size: 11px;
}

.bk-error-banner__msg {
  margin: 0;
  font-family: var(--fl-font-mono);
  font-size: 12px;
  line-height: 1.5;
  word-break: break-word;
}

.bk-loading-box {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 36px 20px;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-muted);
  font-size: 13px;
}

.bk-step-stack {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.bk-output-card {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  overflow: hidden;
}

.bk-output-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 10px 14px;
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

.bk-output-card__header:hover {
  background: var(--fl-bg-hover);
}

.bk-output-card__left {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}

.bk-changed-pill {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  background: var(--fl-accent-subtle);
  border: 1px solid var(--fl-accent-border);
  color: var(--fl-accent);
  font-size: 11px;
  font-weight: 500;
}

.bk-output-copy {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.bk-output-copy:hover {
  color: var(--fl-fg-primary);
}

.bk-output-card__body {
  margin: 0;
  padding: 12px 16px;
  border-top: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-editor);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 12px;
  line-height: 1.55;
  overflow: auto;
  max-height: 300px;
}

.bk-spin {
  animation: bk-rotate 1s linear infinite;
}

@keyframes bk-rotate {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

.bk-build-meta__item--queue {
  color: var(--fl-accent);
}
</style>
