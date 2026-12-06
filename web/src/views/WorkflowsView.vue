<script setup lang="ts">
/**
 * Buildkite 风格流水线总览视图（Pipelines Dashboard）：
 * - 顶部 4 格高对比工程指标条（总流水线、启用数、实时运行、历史成功率）；
 * - 工具栏（名称/ID 搜索 + 状态筛选 + 模板快捷创建）；
 * - 流水线卡片列表：左侧状态指示 + 名称/ID/触发器/目标设备，中部最近一次构建摘要（#构建号、备注、状态与耗时，点击直达该构建），
 *   右侧 25 根柱状构建历史 Sparkline（点击任意柱条直达对应构建）与「新建运行（New Build）」按钮。
 */

import {
  CheckCircle2,
  ChevronRight,
  Clock,
  Loader2,
  Play,
  Plus,
  RefreshCw,
  Search,
  Server,
  Square,
  Tag,
  Workflow,
  X,
  XCircle,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {listAgents} from '@/api/agent/agentApi';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import {WORKFLOW_ERROR_CODE} from '@/api/workflow/errorCodes';
import type {
  ExecutionRun,
  ExecutionStatus,
  WorkflowSummary,
} from '@/api/workflow/types';
import {listWorkflows, runWorkflow} from '@/api/workflow/workflowApi';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import BuildHistorySparkline from '@/components/workflow/BuildHistorySparkline.vue';
import NewBuildModal, {
  type NewBuildPayload,
} from '@/components/workflow/NewBuildModal.vue';
import {useAgentsCache} from '@/composables/useAgentsCache';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {
  formatDurationCompact,
  formatRunTimestamp,
  formatTriggerLabel,
  parseWorkflowOutlineFromSource,
  type WorkflowTemplateKey,
} from '@/utils/workflowTemplates';

type CatalogFilterKey = 'all' | 'enabled' | 'paused' | 'failed';

const {t} = useI18n();
const router = useRouter();
const {cachedAgents, cacheAgentList} = useAgentsCache();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();

const workflows = ref<WorkflowSummary[]>([]);
const loading = ref<boolean>(true);
const refreshing = ref<boolean>(false);

const searchQuery = ref<string>('');
const activeFilter = ref<CatalogFilterKey>('all');

const errorBanner = ref<string | null>(null);
const infoBanner = ref<string | null>(null);

const newBuildTarget = ref<WorkflowSummary | null>(null);
const submittingBuild = ref<boolean>(false);
const modalError = ref<string | null>(null);

let abortController: AbortController | null = null;
let livePollTimer: ReturnType<typeof setInterval> | null = null;

const templateOrder: readonly WorkflowTemplateKey[] = [
  'basic',
  'dag',
  'polling',
  'event',
];

const enabledCount = computed<number>(
  () => workflows.value.filter((item) => item.definition.enabled).length,
);

const pausedCount = computed<number>(
  () => workflows.value.length - enabledCount.value,
);

const activeRunsCount = computed<number>(() =>
  workflows.value.reduce((acc, item) => acc + item.snapshot.activeRuns, 0),
);

const totalRunsCount = computed<number>(() =>
  workflows.value.reduce((acc, item) => acc + item.snapshot.totalRuns, 0),
);

const succeededRunsCount = computed<number>(() =>
  workflows.value.reduce((acc, item) => acc + item.snapshot.succeededRuns, 0),
);

const failedRunsCount = computed<number>(() =>
  workflows.value.reduce((acc, item) => acc + item.snapshot.failedRuns, 0),
);

const failedWorkflowsCount = computed<number>(
  () =>
    workflows.value.filter((item) => {
      const status = item.snapshot.lastRun?.status;
      return status === 'FAILED' || status === 'TIMEOUT';
    }).length,
);

const successRateText = computed<string>(() => {
  const finished = succeededRunsCount.value + failedRunsCount.value;
  if (finished === 0) {
    return '—';
  }
  const pct = (succeededRunsCount.value / finished) * 100;
  return `${pct.toFixed(pct === 100 ? 0 : 1)}%`;
});

const defaultAgent = computed(
  () => cachedAgents.value.find((a) => a.isDefault) ?? null,
);

const filteredWorkflows = computed<WorkflowSummary[]>(() => {
  const q = searchQuery.value.trim().toLowerCase();
  return [...workflows.value]
    .filter((item) => {
      if (activeFilter.value === 'enabled' && !item.definition.enabled) {
        return false;
      }
      if (activeFilter.value === 'paused' && item.definition.enabled) {
        return false;
      }
      if (activeFilter.value === 'failed') {
        const lastStatus = item.snapshot.lastRun?.status;
        if (lastStatus !== 'FAILED' && lastStatus !== 'TIMEOUT') {
          return false;
        }
      }
      if (!q) {
        return true;
      }
      return (
        item.definition.name.toLowerCase().includes(q) ||
        item.definition.id.toLowerCase().includes(q)
      );
    })
    .sort((a, b) => {
      if (b.snapshot.activeRuns !== a.snapshot.activeRuns) {
        return b.snapshot.activeRuns - a.snapshot.activeRuns;
      }
      if (a.definition.enabled !== b.definition.enabled) {
        return a.definition.enabled ? -1 : 1;
      }
      return a.definition.name.localeCompare(b.definition.name);
    });
});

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

async function fetchWorkflows(options: {silent?: boolean} = {}): Promise<void> {
  abortController?.abort();
  abortController = new AbortController();
  const signal = abortController.signal;

  if (!options.silent) {
    refreshing.value = true;
    errorBanner.value = null;
  }

  try {
    const res = await listWorkflows(signal);
    if (signal.aborted) {
      return;
    }
    workflows.value = res.items;
  } catch (error) {
    if (signal.aborted) {
      return;
    }
    if (await handleApiAuthError(error)) {
      return;
    }
    if (!options.silent) {
      errorBanner.value = resolveErrorText(error, t('workflows.loadError'));
    }
  } finally {
    if (!signal.aborted) {
      loading.value = false;
      refreshing.value = false;
    }
  }
}

async function refreshAgentsQuietly(): Promise<void> {
  try {
    const res = await listAgents();
    cacheAgentList(res.agents);
  } catch {
    // 忽略静默拉取失败
  }
}

function getStepCount(item: WorkflowSummary): number {
  const outline = parseWorkflowOutlineFromSource(
    item.definition.sourceCode || item.definition.script,
    item.definition.steps,
  );
  return outline.steps.length;
}

function isTagRoutedPipeline(item: WorkflowSummary): boolean {
  return (
    !item.definition.agentId?.trim() &&
    (item.definition.agentTags?.length ?? 0) > 0
  );
}

function resolvePipelineAgentLabel(item: WorkflowSummary): string {
  const explicitId = item.definition.agentId?.trim();
  if (explicitId) {
    const matched = cachedAgents.value.find((a) => a.id === explicitId);
    return matched?.hostname || explicitId.slice(0, 10);
  }
  if (item.definition.agentTags && item.definition.agentTags.length > 0) {
    return item.definition.agentTags.join(', ');
  }
  if (defaultAgent.value) {
    return `${defaultAgent.value.hostname || defaultAgent.value.id.slice(0, 10)}`;
  }
  return t('workflows.form.agentDefaultUnset');
}

function statusTone(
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

function latestRunMessage(run: ExecutionRun): string {
  const msg = run.message?.trim();
  if (msg) {
    return msg;
  }
  return t('workflows.buildkite.defaultBuildMessage', {
    source: t(`workflows.sourceLabels.${run.triggerSource}`),
  });
}

async function openPipeline(
  workflowId: string,
  options?: {tab?: 'builds' | 'code' | 'settings'; runId?: string},
): Promise<void> {
  const query: Record<string, string> = {};
  if (options?.tab) {
    query.tab = options.tab;
  }
  if (options?.runId) {
    query.runId = options.runId;
  }
  await router.push({
    name: ROUTE_NAMES.WORKFLOW_DETAIL,
    params: {workflowId},
    query: Object.keys(query).length > 0 ? query : undefined,
  });
}

async function openNewWorkflow(template?: WorkflowTemplateKey): Promise<void> {
  await router.push({
    name: ROUTE_NAMES.WORKFLOW_NEW,
    query: template ? {template} : undefined,
  });
}

function openNewBuildDialog(event: MouseEvent, item: WorkflowSummary): void {
  event.stopPropagation();
  modalError.value = null;
  newBuildTarget.value = item;
  void refreshAgentsQuietly();
}

async function handleSubmitNewBuild(payload: NewBuildPayload): Promise<void> {
  const target = newBuildTarget.value;
  if (!target || submittingBuild.value) {
    return;
  }
  submittingBuild.value = true;
  modalError.value = null;
  try {
    const run = await runWorkflow(target.definition.id, {
      async: true,
      message: payload.message,
      agentId: payload.agentId,
      agentTags: payload.agentTags,
      bindings: payload.bindings,
    });
    newBuildTarget.value = null;
    await openPipeline(target.definition.id, {
      tab: 'builds',
      runId: run.runId,
    });
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    modalError.value = resolveErrorText(error, 'Execution failed');
  } finally {
    submittingBuild.value = false;
  }
}

function resetFilters(): void {
  searchQuery.value = '';
  activeFilter.value = 'all';
}

onMounted(() => {
  void fetchWorkflows();
  void refreshAgentsQuietly();
  livePollTimer = setInterval(() => {
    if (activeRunsCount.value > 0) {
      void fetchWorkflows({silent: true});
    }
  }, 3000);
});

onUnmounted(() => {
  abortController?.abort();
  if (livePollTimer !== null) {
    clearInterval(livePollTimer);
    livePollTimer = null;
  }
});
</script>

<template>
  <div class="bk-catalog">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="secondary"
        size="sm"
        :loading="refreshing"
        :disabled="loggingOut"
        @click="fetchWorkflows()"
      >
        <RefreshCw v-if="!refreshing" :size="13" aria-hidden="true" />
        <span>{{ t('workflows.refreshAction') }}</span>
      </FlButton>

      <FlButton
        variant="primary"
        size="sm"
        :disabled="loggingOut"
        @click="openNewWorkflow()"
      >
        <Plus :size="13" aria-hidden="true" />
        <span>{{ t('workflows.newAction') }}</span>
      </FlButton>
    </Teleport>

    <header class="bk-catalog__header">
      <div>
        <h1 class="bk-catalog__title">{{ t('workflows.title') }}</h1>
        <p class="bk-catalog__subtitle">
          {{ t('workflows.catalog.subtitle') }}
        </p>
      </div>
    </header>

    <Transition name="fl-fade-slide">
      <FlAlert v-if="errorBanner" variant="error">
        <div class="bk-alert-row">
          <span>{{ errorBanner }}</span>
          <button
            type="button"
            class="bk-icon-btn"
            :aria-label="t('workflows.closeAlert')"
            @click="errorBanner = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>
    </Transition>

    <Transition name="fl-fade-slide">
      <FlAlert v-if="infoBanner" variant="success">
        <div class="bk-alert-row">
          <span>{{ infoBanner }}</span>
          <button
            type="button"
            class="bk-icon-btn"
            :aria-label="t('workflows.closeAlert')"
            @click="infoBanner = null"
          >
            <X :size="13" aria-hidden="true" />
          </button>
        </div>
      </FlAlert>
    </Transition>

    <!-- 顶部 4 格汇总指标条 -->
    <section class="bk-metrics-strip" aria-label="Pipeline metrics">
      <div class="bk-metric-cell">
        <span class="bk-metric-cell__label">
          {{ t('workflows.catalog.metricTotal') }}
        </span>
        <div class="bk-metric-cell__row">
          <span class="bk-metric-cell__value">{{ workflows.length }}</span>
          <span class="bk-metric-cell__sub">
            {{ t('workflows.catalog.pausedSub', {count: pausedCount}) }}
          </span>
        </div>
      </div>

      <div class="bk-metric-cell">
        <span class="bk-metric-cell__label">
          {{ t('workflows.catalog.metricEnabled') }}
        </span>
        <div class="bk-metric-cell__row">
          <span
            class="bk-dot"
            :class="enabledCount > 0 ? 'bk-dot--ok' : 'bk-dot--neutral'"
            aria-hidden="true"
          />
          <span class="bk-metric-cell__value">
            {{ enabledCount }}
            <span class="bk-metric-cell__denom">/ {{ workflows.length }}</span>
          </span>
        </div>
      </div>

      <div class="bk-metric-cell">
        <span class="bk-metric-cell__label">
          {{ t('workflows.catalog.metricActiveRuns') }}
        </span>
        <div class="bk-metric-cell__row">
          <span
            class="bk-dot"
            :class="
              activeRunsCount > 0
                ? 'bk-dot--info bk-dot--pulse'
                : 'bk-dot--neutral'
            "
            aria-hidden="true"
          />
          <span class="bk-metric-cell__value">{{ activeRunsCount }}</span>
          <span class="bk-metric-cell__sub">
            {{ t('workflows.totalRunsLabel', {count: totalRunsCount}) }}
          </span>
        </div>
      </div>

      <div class="bk-metric-cell">
        <span class="bk-metric-cell__label">
          {{ t('workflows.catalog.metricSuccessRate') }}
        </span>
        <div class="bk-metric-cell__row">
          <span class="bk-metric-cell__value">{{ successRateText }}</span>
          <span class="bk-metric-cell__sub">
            {{
              totalRunsCount > 0
                ? t('dashboard.metrics.runsBreakdown', {
                    succeeded: succeededRunsCount,
                    failed: failedRunsCount,
                  })
                : t('dashboard.metrics.noRunsYet')
            }}
          </span>
        </div>
      </div>
    </section>

    <!-- 搜索、筛选与快捷模板栏 -->
    <section class="bk-toolbar">
      <div class="bk-toolbar__left">
        <div class="bk-search">
          <Search :size="14" class="bk-search__icon" aria-hidden="true" />
          <input
            v-model="searchQuery"
            type="search"
            class="bk-search__input"
            :placeholder="t('workflows.catalog.searchPlaceholder')"
          />
        </div>

        <div class="bk-filter-group" role="tablist">
          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'all'"
            class="bk-filter-btn"
            :class="{'bk-filter-btn--active': activeFilter === 'all'}"
            @click="activeFilter = 'all'"
          >
            <span>{{ t('workflows.catalog.filterAll') }}</span>
            <span class="bk-filter-btn__count">{{ workflows.length }}</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'enabled'"
            class="bk-filter-btn"
            :class="{'bk-filter-btn--active': activeFilter === 'enabled'}"
            @click="activeFilter = 'enabled'"
          >
            <span>{{ t('workflows.catalog.filterEnabled') }}</span>
            <span class="bk-filter-btn__count">{{ enabledCount }}</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'paused'"
            class="bk-filter-btn"
            :class="{'bk-filter-btn--active': activeFilter === 'paused'}"
            @click="activeFilter = 'paused'"
          >
            <span>{{ t('workflows.catalog.filterPaused') }}</span>
            <span class="bk-filter-btn__count">{{ pausedCount }}</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'failed'"
            class="bk-filter-btn"
            :class="{'bk-filter-btn--active': activeFilter === 'failed'}"
            @click="activeFilter = 'failed'"
          >
            <span>{{ t('workflows.catalog.filterFailed') }}</span>
            <span class="bk-filter-btn__count">{{ failedWorkflowsCount }}</span>
          </button>
        </div>
      </div>

      <div class="bk-toolbar__templates">
        <span class="bk-toolbar__tpl-label">{{
          t('workflows.templatesTitle')
        }}</span>
        <button
          v-for="tplKey in templateOrder"
          :key="tplKey"
          type="button"
          class="bk-tpl-chip"
          @click="openNewWorkflow(tplKey)"
        >
          <Plus :size="11" aria-hidden="true" />
          <span>{{ t(`workflows.templates.${tplKey}`) }}</span>
        </button>
      </div>
    </section>

    <!-- 加载 / 空态 -->
    <div v-if="loading" class="bk-empty-panel">
      <Loader2 :size="18" class="bk-spin" aria-hidden="true" />
      <span>{{ t('workflows.loadingList') }}</span>
    </div>

    <div v-else-if="workflows.length === 0" class="bk-empty-panel">
      <Workflow :size="26" class="bk-empty-panel__icon" aria-hidden="true" />
      <h2 class="bk-empty-panel__title">{{ t('workflows.emptyTitle') }}</h2>
      <p class="bk-empty-panel__desc">{{ t('workflows.emptyDescription') }}</p>
      <div class="bk-empty-panel__actions">
        <FlButton variant="primary" size="sm" @click="openNewWorkflow('basic')">
          <Plus :size="13" aria-hidden="true" />
          <span>{{ t('workflows.newAction') }}</span>
        </FlButton>
      </div>
    </div>

    <div v-else-if="filteredWorkflows.length === 0" class="bk-empty-panel">
      <p class="bk-empty-panel__desc">{{ t('workflows.catalog.noMatches') }}</p>
      <FlButton variant="secondary" size="sm" @click="resetFilters">
        {{ t('workflows.catalog.resetFilters') }}
      </FlButton>
    </div>

    <!-- Buildkite 风格流水线卡片列表 -->
    <section v-else class="bk-pipeline-list" aria-label="Pipelines">
      <article
        v-for="item in filteredWorkflows"
        :key="item.definition.id"
        class="bk-pipeline-card"
        :class="`bk-pipeline-card--${statusTone(item.snapshot.lastRun?.status)}`"
        @click="openPipeline(item.definition.id)"
      >
        <!-- 左列：流水线标识与元信息 -->
        <div class="bk-pipeline-card__identity">
          <div class="bk-pipeline-card__title-row">
            <span
              class="bk-status-dot"
              :class="`bk-status-dot--${statusTone(item.snapshot.lastRun?.status)}`"
              aria-hidden="true"
            />
            <span class="bk-pipeline-card__name">
              {{ item.definition.name }}
            </span>
            <code class="bk-pipeline-card__id">{{ item.definition.id }}</code>
            <span
              v-if="!item.definition.enabled"
              class="bk-state-pill bk-state-pill--paused"
            >
              {{ t('workflows.pausedTag') }}
            </span>
            <span
              v-if="item.snapshot.activeRuns > 0"
              class="bk-state-pill bk-state-pill--running"
            >
              <Loader2 :size="10" class="bk-spin" aria-hidden="true" />
              <span>{{ item.snapshot.activeRuns }}</span>
            </span>
          </div>

          <div class="bk-pipeline-card__sub-row">
            <span class="bk-sub-chip">
              <Clock :size="11" aria-hidden="true" />
              <span>
                {{
                  formatTriggerLabel(
                    item.definition.trigger,
                    t('workflows.triggers.MANUAL'),
                  )
                }}
              </span>
            </span>

            <span
              class="bk-sub-chip"
              :class="{'bk-sub-chip--queue': isTagRoutedPipeline(item)}"
            >
              <Tag v-if="isTagRoutedPipeline(item)" :size="11" aria-hidden="true" />
              <Server v-else :size="11" aria-hidden="true" />
              <span class="bk-mono">{{ resolvePipelineAgentLabel(item) }}</span>
            </span>

            <span v-if="getStepCount(item) > 0" class="bk-sub-chip">
              {{ t('workflows.dslStepsCount', {count: getStepCount(item)}) }}
            </span>

            <span class="bk-sub-chip bk-sub-chip--muted">
              {{
                t('workflows.buildkite.buildsCountMeta', {
                  count: item.snapshot.totalRuns,
                })
              }}
            </span>
          </div>
        </div>

        <!-- 中列：最近一次构建摘要（点击直达构建详情） -->
        <div class="bk-pipeline-card__latest">
          <button
            v-if="item.snapshot.lastRun"
            type="button"
            class="bk-latest-btn"
            @click.stop="
              openPipeline(item.definition.id, {
                tab: 'builds',
                runId: item.snapshot.lastRun.runId,
              })
            "
          >
            <div class="bk-latest-btn__top">
              <span
                class="bk-latest-icon"
                :class="`bk-latest-icon--${statusTone(item.snapshot.lastRun.status)}`"
              >
                <Loader2
                  v-if="
                    item.snapshot.lastRun.status === 'RUNNING' ||
                    item.snapshot.lastRun.status === 'PENDING'
                  "
                  :size="13"
                  class="bk-spin"
                  aria-hidden="true"
                />
                <CheckCircle2
                  v-else-if="item.snapshot.lastRun.status === 'SUCCEEDED'"
                  :size="13"
                  aria-hidden="true"
                />
                <XCircle
                  v-else-if="
                    item.snapshot.lastRun.status === 'FAILED' ||
                    item.snapshot.lastRun.status === 'TIMEOUT'
                  "
                  :size="13"
                  aria-hidden="true"
                />
                <Square v-else :size="11" aria-hidden="true" />
              </span>
              <span class="bk-latest-num">
                #{{ item.snapshot.lastRun.runNumber || '—' }}
              </span>
              <span class="bk-latest-msg">
                {{ latestRunMessage(item.snapshot.lastRun) }}
              </span>
            </div>
            <div class="bk-latest-btn__meta">
              <span class="bk-mono">
                {{ formatDurationCompact(item.snapshot.lastRun.durationMs) }}
              </span>
              <span>·</span>
              <span>
                {{ formatRunTimestamp(item.snapshot.lastRun.startedAt) }}
              </span>
            </div>
          </button>

          <span v-else class="bk-latest-empty">
            {{ t('workflows.buildkite.latestBuildEmpty') }}
          </span>
        </div>

        <!-- 右列：Buildkite 25 根构建历史 Sparkline + 新建运行按钮 -->
        <div class="bk-pipeline-card__right">
          <BuildHistorySparkline
            :runs="item.snapshot.recentRuns ?? []"
            :max-bars="25"
            @select-run="
              (runId) =>
                openPipeline(item.definition.id, {tab: 'builds', runId})
            "
          />

          <FlButton
            variant="secondary"
            size="sm"
            :disabled="!item.definition.enabled"
            @click="openNewBuildDialog($event, item)"
          >
            <Play :size="12" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.newBuildAction') }}</span>
          </FlButton>

          <ChevronRight
            :size="15"
            class="bk-pipeline-card__chevron"
            aria-hidden="true"
          />
        </div>
      </article>
    </section>

    <NewBuildModal
      :open="newBuildTarget !== null"
      :workflow-name="newBuildTarget?.definition.name ?? ''"
      :default-agent-id="newBuildTarget?.definition.agentId ?? null"
      :default-agent-tags="newBuildTarget?.definition.agentTags ?? []"
      :agents="cachedAgents"
      :submitting="submittingBuild"
      :error-message="modalError"
      @close="newBuildTarget = null"
      @submit="handleSubmitNewBuild"
    />
  </div>
</template>

<style scoped>
.bk-catalog {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.bk-catalog__header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
}

.bk-catalog__title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

.bk-catalog__subtitle {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--fl-fg-muted);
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
  height: 24px;
  border: none;
  border-radius: var(--fl-radius-sm);
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.bk-metrics-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  overflow: hidden;
  box-shadow: var(--fl-shadow-card);
}

.bk-metric-cell {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 13px 16px;
  border-right: 1px solid var(--fl-border-subtle);
}

.bk-metric-cell:last-child {
  border-right: none;
}

.bk-metric-cell__label {
  font-size: 11px;
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  color: var(--fl-fg-muted);
}

.bk-metric-cell__row {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.bk-metric-cell__value {
  font-family: var(--fl-font-mono);
  font-size: 20px;
  font-weight: 700;
  color: var(--fl-fg-primary);
  font-variant-numeric: tabular-nums;
}

.bk-metric-cell__denom {
  font-size: 13px;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.bk-metric-cell__sub {
  font-size: 12px;
  color: var(--fl-fg-muted);
}

.bk-dot {
  width: 8px;
  height: 8px;
  border-radius: var(--fl-radius-full);
  align-self: center;
  flex-shrink: 0;
}

.bk-dot--ok {
  background: var(--fl-status-ok);
}

.bk-dot--info {
  background: var(--fl-status-info);
}

.bk-dot--neutral {
  background: var(--fl-border-default);
}

.bk-dot--pulse {
  animation: bk-pulse 1.5s ease-in-out infinite;
}

.bk-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.bk-toolbar__left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.bk-search {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 0 10px;
  height: 32px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  min-width: 220px;
}

.bk-search:focus-within {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.bk-search__icon {
  color: var(--fl-fg-muted);
  flex-shrink: 0;
}

.bk-search__input {
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  font-size: 12.5px;
  width: 100%;
  outline: none;
}

.bk-filter-group {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 3px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
}

.bk-filter-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 9px;
  border: none;
  border-radius: var(--fl-radius-sm);
  background: transparent;
  color: var(--fl-fg-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.bk-filter-btn:hover {
  color: var(--fl-fg-primary);
}

.bk-filter-btn--active {
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  box-shadow: var(--fl-shadow-card);
}

.bk-filter-btn__count {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-toolbar__templates {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.bk-toolbar__tpl-label {
  font-size: 11.5px;
  color: var(--fl-fg-muted);
  margin-right: 2px;
}

.bk-tpl-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    color var(--fl-transition-fast),
    background var(--fl-transition-fast);
}

.bk-tpl-chip:hover {
  border-color: var(--fl-accent-border);
  background: var(--fl-accent-subtle);
  color: var(--fl-accent);
}

.bk-empty-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 48px 20px;
  border: 1px dashed var(--fl-border-default);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-muted);
  text-align: center;
}

.bk-empty-panel__icon {
  color: var(--fl-fg-subtle);
}

.bk-empty-panel__title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.bk-empty-panel__desc {
  margin: 0;
  font-size: 12.5px;
  max-width: 440px;
}

.bk-empty-panel__actions {
  margin-top: 6px;
}

.bk-pipeline-list {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  overflow: hidden;
  box-shadow: var(--fl-shadow-card);
}

.bk-pipeline-card {
  display: grid;
  grid-template-columns: minmax(260px, 1.45fr) minmax(200px, 1fr) auto;
  align-items: center;
  gap: 16px;
  padding: 14px 16px;
  border-left: 3px solid transparent;
  border-bottom: 1px solid var(--fl-border-subtle);
  cursor: pointer;
  transition: background var(--fl-transition-fast);
}

.bk-pipeline-card:last-child {
  border-bottom: none;
}

.bk-pipeline-card:hover {
  background: var(--fl-bg-hover);
}

.bk-pipeline-card--ok {
  border-left-color: var(--fl-status-ok);
}

.bk-pipeline-card--error {
  border-left-color: var(--fl-status-error);
}

.bk-pipeline-card--info {
  border-left-color: var(--fl-status-info);
}

.bk-pipeline-card--neutral {
  border-left-color: var(--fl-border-default);
}

.bk-pipeline-card__identity {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.bk-pipeline-card__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.bk-status-dot {
  width: 8px;
  height: 8px;
  border-radius: var(--fl-radius-full);
  flex-shrink: 0;
}

.bk-status-dot--ok {
  background: var(--fl-status-ok);
}

.bk-status-dot--error {
  background: var(--fl-status-error);
}

.bk-status-dot--info {
  background: var(--fl-status-info);
  animation: bk-pulse 1.5s ease-in-out infinite;
}

.bk-status-dot--neutral {
  background: var(--fl-border-default);
}

.bk-pipeline-card__name {
  font-size: 14px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-pipeline-card__id {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  background: var(--fl-bg-subtle);
  border: 1px solid var(--fl-border-subtle);
  color: var(--fl-fg-muted);
  font-family: var(--fl-font-mono);
  font-size: 11px;
  flex-shrink: 0;
}

.bk-state-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  font-size: 11px;
  font-weight: 500;
  flex-shrink: 0;
}

.bk-state-pill--paused {
  background: var(--fl-bg-muted);
  color: var(--fl-fg-muted);
}

.bk-state-pill--running {
  background: var(--fl-status-info-bg);
  color: var(--fl-status-info);
  border: 1px solid var(--fl-status-info-border);
}

.bk-pipeline-card__sub-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding-left: 16px;
}

.bk-sub-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--fl-fg-secondary);
}

.bk-sub-chip--muted {
  color: var(--fl-fg-muted);
}

.bk-pipeline-card__latest {
  min-width: 0;
}

.bk-latest-btn {
  display: flex;
  flex-direction: column;
  gap: 3px;
  max-width: 100%;
  padding: 5px 8px;
  border: 1px solid transparent;
  border-radius: var(--fl-radius-md);
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition:
    background var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.bk-latest-btn:hover {
  background: var(--fl-bg-surface);
  border-color: var(--fl-border-subtle);
}

.bk-latest-btn__top {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.bk-latest-icon {
  display: inline-flex;
  align-items: center;
  flex-shrink: 0;
}

.bk-latest-icon--ok {
  color: var(--fl-status-ok);
}

.bk-latest-icon--error {
  color: var(--fl-status-error);
}

.bk-latest-icon--info {
  color: var(--fl-status-info);
}

.bk-latest-icon--neutral {
  color: var(--fl-status-neutral);
}

.bk-latest-num {
  font-family: var(--fl-font-mono);
  font-size: 12px;
  font-weight: 700;
  color: var(--fl-fg-primary);
  flex-shrink: 0;
}

.bk-latest-msg {
  font-size: 12.5px;
  color: var(--fl-fg-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-latest-btn__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-left: 19px;
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-latest-empty {
  font-size: 12px;
  color: var(--fl-fg-subtle);
}

.bk-pipeline-card__right {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-shrink: 0;
}

.bk-pipeline-card__chevron {
  color: var(--fl-fg-subtle);
}

.bk-mono {
  font-family: var(--fl-font-mono);
  font-variant-numeric: tabular-nums;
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

@keyframes bk-pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.35;
  }
}

@media (max-width: 1100px) {
  .bk-metrics-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .bk-metric-cell:nth-child(2) {
    border-right: none;
  }

  .bk-metric-cell:nth-child(1),
  .bk-metric-cell:nth-child(2) {
    border-bottom: 1px solid var(--fl-border-subtle);
  }

  .bk-pipeline-card {
    grid-template-columns: 1fr;
    gap: 10px;
  }

  .bk-pipeline-card__right {
    justify-content: space-between;
  }
}

.bk-sub-chip--queue {
  color: var(--fl-accent);
}
</style>
