<script setup lang="ts">
/**
 * 工作流目录总览视图（Workflows Catalog）。
 * 采用高对比度工程控制台骨架：汇总指标条 + 搜索筛选与模板快捷入口 + 流程拓扑预览数据表，
 * 支持单行直接触发运行，点击工作流行进入专属工作流详情页（/workflows/:workflowId）。
 */

import {
  ArrowRight,
  CalendarClock,
  Clock,
  KeyRound,
  Play,
  Plus,
  Radio,
  RefreshCw,
  Search,
  Workflow,
  X,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import type {WorkflowSummary} from '@/api/workflow/types';
import {
  listWorkflows,
  publishWorkflowEvent,
  runWorkflow,
} from '@/api/workflow/workflowApi';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';
import WorkflowSecretsPanel from '@/components/workflow/WorkflowSecretsPanel.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {
  formatDurationCompact,
  formatRunTimestamp,
  formatTriggerLabel,
  getExecutionStatusTone,
  parseWorkflowOutlineFromSource,
  WORKFLOW_TEMPLATES,
  type WorkflowTemplateKey,
} from '@/utils/workflowTemplates';

type CatalogFilterKey = 'all' | 'enabled' | 'paused' | 'failed';

const {t} = useI18n();
const router = useRouter();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();

const workflows = ref<WorkflowSummary[]>([]);
const loading = ref<boolean>(true);
const refreshing = ref<boolean>(false);
const runningRowId = ref<string | null>(null);

const searchQuery = ref<string>('');
const activeFilter = ref<CatalogFilterKey>('all');

const showEventPanel = ref<boolean>(false);
const showSecretsPanel = ref<boolean>(false);
const emittingEvent = ref<boolean>(false);
const eventInputType = ref<string>('device.alert');
const eventInputPayload = ref<string>(
  '{\n  "level": "warn",\n  "message": "check required"\n}',
);

const errorBanner = ref<string | null>(null);
const infoBanner = ref<string | null>(null);

let abortController: AbortController | null = null;
let livePollTimer: ReturnType<typeof setInterval> | null = null;

const templateOrder: readonly WorkflowTemplateKey[] = [
  'basic',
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

function resolveErrorText(error: unknown, fallback: string): string {
  if (error instanceof ApiRequestError) {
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

function getPipelineSteps(item: WorkflowSummary): string[] {
  const outline = parseWorkflowOutlineFromSource(
    item.definition.sourceCode || item.definition.script,
    item.definition.steps,
  );
  return outline.steps.map((s) => s.name);
}

function healthSucceededPercent(item: WorkflowSummary): number {
  const finished = item.snapshot.succeededRuns + item.snapshot.failedRuns;
  if (finished === 0) {
    return 0;
  }
  return Math.round((item.snapshot.succeededRuns / finished) * 100);
}

function healthFailedPercent(item: WorkflowSummary): number {
  const finished = item.snapshot.succeededRuns + item.snapshot.failedRuns;
  if (finished === 0) {
    return 0;
  }
  return Math.round((item.snapshot.failedRuns / finished) * 100);
}

async function openWorkflowDetail(
  workflowId: string,
  tab?: 'overview' | 'runs' | 'code' | 'settings',
): Promise<void> {
  await router.push({
    name: ROUTE_NAMES.WORKFLOW_DETAIL,
    params: {workflowId},
    query: tab ? {tab} : undefined,
  });
}

async function openNewWorkflow(template?: WorkflowTemplateKey): Promise<void> {
  await router.push({
    name: ROUTE_NAMES.WORKFLOW_NEW,
    query: template ? {template} : undefined,
  });
}

async function handleQuickRun(
  event: MouseEvent,
  item: WorkflowSummary,
): Promise<void> {
  event.stopPropagation();
  if (runningRowId.value) {
    return;
  }
  const id = item.definition.id;
  runningRowId.value = id;
  errorBanner.value = null;
  infoBanner.value = null;

  try {
    const run = await runWorkflow(id, {async: false});
    await fetchWorkflows({silent: true});
    if (run.status === 'FAILED' || run.status === 'TIMEOUT') {
      errorBanner.value =
        run.errorMessage ||
        t('workflows.catalog.quickRunFailed', {name: item.definition.name});
    } else {
      infoBanner.value = t('workflows.catalog.quickRunDone', {
        name: item.definition.name,
        status: t(`workflows.statusLabels.${run.status}`),
        duration: formatDurationCompact(run.durationMs),
      });
    }
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Execution failed');
  } finally {
    runningRowId.value = null;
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
    await fetchWorkflows({silent: true});
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorText(error, 'Failed to emit event');
  } finally {
    emittingEvent.value = false;
  }
}

function resetFilters(): void {
  searchQuery.value = '';
  activeFilter.value = 'all';
}

onMounted(() => {
  void fetchWorkflows();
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
  <div class="wf-catalog">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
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

    <header class="wf-catalog__header">
      <div>
        <h1 class="wf-catalog__title">{{ t('workflows.title') }}</h1>
        <p class="wf-catalog__subtitle">
          {{ t('workflows.catalog.subtitle') }}
        </p>
      </div>
    </header>

    <!-- 可折叠事件总线发布条 -->
    <Transition name="fl-fade-slide">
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
          <div class="wf-event-panel__field">
            <FlInput
              v-model="eventInputType"
              :label="t('workflows.eventPanel.eventTypeLabel')"
              :placeholder="t('workflows.eventPanel.eventTypePlaceholder')"
            />
          </div>
          <div class="wf-event-panel__field wf-event-panel__field--payload">
            <label class="wf-field-label" for="catalog-event-payload">
              {{ t('workflows.eventPanel.payloadLabel') }}
            </label>
            <textarea
              id="catalog-event-payload"
              v-model="eventInputPayload"
              class="wf-textarea"
              rows="2"
              spellcheck="false"
            />
          </div>
          <div class="wf-event-panel__action">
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
        </div>
      </section>
    </Transition>

    <Transition name="fl-fade-slide">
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
    </Transition>

    <Transition name="fl-fade-slide">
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
    </Transition>

    <!-- 顶部 4 格高对比度汇总指标条 -->
    <section class="wf-summary-strip" aria-label="Workflow summary">
      <div class="wf-summary-cell">
        <span class="wf-summary-cell__label">
          {{ t('workflows.catalog.metricTotal') }}
        </span>
        <div class="wf-summary-cell__row">
          <span class="wf-summary-cell__value">{{ workflows.length }}</span>
          <span class="wf-summary-cell__sub">
            {{ t('workflows.catalog.pausedSub', {count: pausedCount}) }}
          </span>
        </div>
      </div>

      <div class="wf-summary-cell">
        <span class="wf-summary-cell__label">
          {{ t('workflows.catalog.metricEnabled') }}
        </span>
        <div class="wf-summary-cell__row">
          <span
            :class="[
              'wf-dot',
              enabledCount > 0 ? 'wf-dot--ok' : 'wf-dot--neutral',
            ]"
            aria-hidden="true"
          />
          <span class="wf-summary-cell__value">
            {{ enabledCount }}
            <span class="wf-summary-cell__denom">/ {{ workflows.length }}</span>
          </span>
        </div>
      </div>

      <div class="wf-summary-cell">
        <span class="wf-summary-cell__label">
          {{ t('workflows.catalog.metricActiveRuns') }}
        </span>
        <div class="wf-summary-cell__row">
          <span
            :class="[
              'wf-dot',
              activeRunsCount > 0 ? 'wf-dot--info wf-dot--pulse' : 'wf-dot--neutral',
            ]"
            aria-hidden="true"
          />
          <span class="wf-summary-cell__value">{{ activeRunsCount }}</span>
          <span class="wf-summary-cell__sub">
            {{ t('workflows.totalRunsLabel', {count: totalRunsCount}) }}
          </span>
        </div>
      </div>

      <div class="wf-summary-cell">
        <span class="wf-summary-cell__label">
          {{ t('workflows.catalog.metricSuccessRate') }}
        </span>
        <div class="wf-summary-cell__row">
          <span class="wf-summary-cell__value">{{ successRateText }}</span>
          <span class="wf-summary-cell__sub">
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

    <!-- 筛选工具栏与模板快捷入口 -->
    <section class="wf-toolbar">
      <div class="wf-toolbar__left">
        <div class="wf-search">
          <Search :size="14" class="wf-search__icon" aria-hidden="true" />
          <input
            v-model="searchQuery"
            type="search"
            class="wf-search__input"
            :placeholder="t('workflows.catalog.searchPlaceholder')"
          />
        </div>

        <div class="wf-filter-group" role="tablist">
          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'all'"
            :class="[
              'wf-filter-btn',
              {'wf-filter-btn--active': activeFilter === 'all'},
            ]"
            @click="activeFilter = 'all'"
          >
            <span>{{ t('workflows.catalog.filterAll') }}</span>
            <span class="wf-filter-btn__count">{{ workflows.length }}</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'enabled'"
            :class="[
              'wf-filter-btn',
              {'wf-filter-btn--active': activeFilter === 'enabled'},
            ]"
            @click="activeFilter = 'enabled'"
          >
            <span>{{ t('workflows.catalog.filterEnabled') }}</span>
            <span class="wf-filter-btn__count">{{ enabledCount }}</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'paused'"
            :class="[
              'wf-filter-btn',
              {'wf-filter-btn--active': activeFilter === 'paused'},
            ]"
            @click="activeFilter = 'paused'"
          >
            <span>{{ t('workflows.catalog.filterPaused') }}</span>
            <span class="wf-filter-btn__count">{{ pausedCount }}</span>
          </button>

          <button
            type="button"
            role="tab"
            :aria-selected="activeFilter === 'failed'"
            :class="[
              'wf-filter-btn',
              {'wf-filter-btn--active': activeFilter === 'failed'},
            ]"
            @click="activeFilter = 'failed'"
          >
            <span>{{ t('workflows.catalog.filterFailed') }}</span>
            <span
              :class="[
                'wf-filter-btn__count',
                {'wf-filter-btn__count--error': failedWorkflowsCount > 0},
              ]"
            >
              {{ failedWorkflowsCount }}
            </span>
          </button>
        </div>
      </div>

      <div class="wf-toolbar__templates">
        <span class="wf-toolbar__templates-label">
          {{ t('workflows.templatesTitle') }}:
        </span>
        <button
          v-for="tplKey in templateOrder"
          :key="tplKey"
          type="button"
          class="wf-tpl-pill"
          @click="openNewWorkflow(tplKey)"
        >
          <Plus :size="11" aria-hidden="true" />
          <span>{{ t(`workflows.templates.${tplKey}`) }}</span>
        </button>
      </div>
    </section>

    <!-- 主内容区：加载态 / 空态（含模板引导卡片）/ 工作流拓扑数据表 -->
    <section class="wf-table-panel">
      <div v-if="loading && workflows.length === 0" class="wf-empty-box">
        <span class="wf-empty-box__desc">{{ t('workflows.loadingList') }}</span>
      </div>

      <div v-else-if="workflows.length === 0" class="wf-empty-box">
        <div class="wf-empty-box__icon">
          <Workflow :size="22" aria-hidden="true" />
        </div>
        <h2 class="wf-empty-box__title">{{ t('workflows.emptyTitle') }}</h2>
        <p class="wf-empty-box__desc">{{ t('workflows.emptyDescription') }}</p>

        <div class="wf-starter-grid">
          <button
            v-for="tplKey in templateOrder"
            :key="tplKey"
            type="button"
            class="wf-starter-card"
            @click="openNewWorkflow(tplKey)"
          >
            <div class="wf-starter-card__head">
              <span class="wf-starter-card__name">
                {{ t(`workflows.templates.${tplKey}`) }}
              </span>
              <code class="wf-mono-chip">
                {{ WORKFLOW_TEMPLATES[tplKey].triggerType }}
              </code>
            </div>
            <div class="wf-starter-card__chain">
              <template v-if="WORKFLOW_TEMPLATES[tplKey].steps.length > 0">
                <template
                  v-for="(stepName, idx) in WORKFLOW_TEMPLATES[tplKey].steps"
                  :key="stepName"
                >
                  <span v-if="idx > 0" class="wf-step-arrow">→</span>
                  <span class="wf-step-chip">{{ stepName }}</span>
                </template>
              </template>
              <span v-else class="wf-step-chip">run(ctx)</span>
            </div>
            <span class="wf-starter-card__cta">
              <span>{{ t('workflows.catalog.useTemplate') }}</span>
              <ArrowRight :size="12" aria-hidden="true" />
            </span>
          </button>
        </div>
      </div>

      <div v-else-if="filteredWorkflows.length === 0" class="wf-empty-box">
        <p class="wf-empty-box__desc">{{ t('workflows.catalog.noMatches') }}</p>
        <FlButton variant="secondary" size="sm" @click="resetFilters">
          {{ t('workflows.catalog.resetFilters') }}
        </FlButton>
      </div>

      <div v-else class="wf-table-wrap">
        <table class="wf-table">
          <thead>
            <tr>
              <th>{{ t('workflows.catalog.colWorkflow') }}</th>
              <th>{{ t('workflows.catalog.colPipeline') }}</th>
              <th class="wf-col--hide-md">
                {{ t('workflows.catalog.colTrigger') }}
              </th>
              <th>{{ t('workflows.catalog.colLatestRun') }}</th>
              <th class="wf-col--hide-sm wf-col--right">
                {{ t('workflows.catalog.colHealth') }}
              </th>
              <th class="wf-col--right">
                {{ t('workflows.catalog.colActions') }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="item in filteredWorkflows"
              :key="item.definition.id"
              class="wf-table__row"
              @click="openWorkflowDetail(item.definition.id)"
            >
              <!-- 工作流名称与状态 -->
              <td>
                <div class="wf-name-cell">
                  <span
                    :class="[
                      'wf-dot',
                      item.snapshot.activeRuns > 0
                        ? 'wf-dot--info wf-dot--pulse'
                        : item.definition.enabled
                          ? 'wf-dot--ok'
                          : 'wf-dot--neutral',
                    ]"
                    :title="
                      item.snapshot.activeRuns > 0
                        ? t('workflows.runningTag')
                        : item.definition.enabled
                          ? t('workflows.enabledTag')
                          : t('workflows.pausedTag')
                    "
                  />
                  <div class="wf-name-cell__meta">
                    <div class="wf-name-cell__top">
                      <span class="wf-name-cell__name">
                        {{ item.definition.name }}
                      </span>
                      <span
                        v-if="item.definition.hasDsl"
                        class="wf-dsl-badge"
                      >
                        {{ t('workflows.dslTag') }}
                      </span>
                      <span
                        v-if="!item.definition.enabled"
                        class="wf-paused-badge"
                      >
                        {{ t('workflows.pausedTag') }}
                      </span>
                    </div>
                    <code class="wf-name-cell__id">
                      {{ item.definition.id }}
                    </code>
                  </div>
                </div>
              </td>

              <!-- 流水线步骤链预览 -->
              <td>
                <div class="wf-chain">
                  <template v-if="getPipelineSteps(item).length > 0">
                    <template
                      v-for="(stepName, idx) in getPipelineSteps(item).slice(
                        0,
                        3,
                      )"
                      :key="`${item.definition.id}-${idx}-${stepName}`"
                    >
                      <span v-if="idx > 0" class="wf-step-arrow">→</span>
                      <span class="wf-step-chip">{{ stepName }}</span>
                    </template>
                    <span
                      v-if="getPipelineSteps(item).length > 3"
                      class="wf-step-more"
                    >
                      +{{ getPipelineSteps(item).length - 3 }}
                    </span>
                  </template>
                  <span v-else class="wf-step-chip wf-step-chip--fn">
                    run(ctx)
                  </span>
                </div>
              </td>

              <!-- 触发器 -->
              <td class="wf-col--hide-md">
                <span class="wf-trigger-cell">
                  <Clock
                    v-if="item.definition.trigger.type === 'INTERVAL'"
                    :size="13"
                    aria-hidden="true"
                  />
                  <CalendarClock
                    v-else-if="item.definition.trigger.type === 'CRON'"
                    :size="13"
                    aria-hidden="true"
                  />
                  <Radio
                    v-else-if="item.definition.trigger.type === 'EVENT'"
                    :size="13"
                    aria-hidden="true"
                  />
                  <Play v-else :size="12" aria-hidden="true" />
                  <code class="wf-trigger-cell__text">
                    {{
                      formatTriggerLabel(
                        item.definition.trigger,
                        t('workflows.triggers.MANUAL'),
                      )
                    }}
                  </code>
                </span>
              </td>

              <!-- 最近运行 -->
              <td>
                <div v-if="item.snapshot.lastRun" class="wf-lastrun">
                  <span
                    :class="[
                      'wf-status-pill',
                      `wf-status-pill--${getExecutionStatusTone(item.snapshot.lastRun.status)}`,
                    ]"
                  >
                    {{
                      t(`workflows.statusLabels.${item.snapshot.lastRun.status}`)
                    }}
                  </span>
                  <span class="wf-lastrun__meta">
                    {{ formatDurationCompact(item.snapshot.lastRun.durationMs) }}
                    ·
                    {{ formatRunTimestamp(item.snapshot.lastRun.startedAt) }}
                  </span>
                </div>
                <span v-else class="wf-cell-muted">
                  {{ t('dashboard.workflowsPanel.neverRun') }}
                </span>
              </td>

              <!-- 运行统计与健康条 -->
              <td class="wf-col--hide-sm wf-col--right">
                <div class="wf-health-cell">
                  <div class="wf-health-cell__nums">
                    <span class="wf-health-cell__total">
                      {{ item.snapshot.totalRuns }}
                    </span>
                    <span
                      v-if="item.snapshot.totalRuns > 0"
                      class="wf-health-cell__split"
                    >
                      <span class="wf-num-ok">
                        {{ item.snapshot.succeededRuns }}
                      </span>
                      /
                      <span
                        :class="{
                          'wf-num-err': item.snapshot.failedRuns > 0,
                        }"
                      >
                        {{ item.snapshot.failedRuns }}
                      </span>
                    </span>
                  </div>
                  <div
                    v-if="
                      item.snapshot.succeededRuns + item.snapshot.failedRuns > 0
                    "
                    class="wf-health-bar"
                    aria-hidden="true"
                  >
                    <span
                      class="wf-health-bar__ok"
                      :style="{width: `${healthSucceededPercent(item)}%`}"
                    />
                    <span
                      class="wf-health-bar__err"
                      :style="{width: `${healthFailedPercent(item)}%`}"
                    />
                  </div>
                </div>
              </td>

              <!-- 操作列 -->
              <td class="wf-col--right" @click.stop>
                <div class="wf-row-actions">
                  <FlButton
                    variant="secondary"
                    size="sm"
                    :loading="runningRowId === item.definition.id"
                    :disabled="
                      runningRowId !== null &&
                      runningRowId !== item.definition.id
                    "
                    @click="handleQuickRun($event, item)"
                  >
                    <Play
                      v-if="runningRowId !== item.definition.id"
                      :size="12"
                      aria-hidden="true"
                    />
                    <span>{{ t('workflows.actions.runSync') }}</span>
                  </FlButton>

                  <button
                    type="button"
                    class="wf-open-btn"
                    :title="t('workflows.catalog.openAction')"
                    @click="openWorkflowDetail(item.definition.id)"
                  >
                    <span>{{ t('workflows.catalog.openAction') }}</span>
                    <ArrowRight :size="13" aria-hidden="true" />
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <WorkflowSecretsPanel
      :open="showSecretsPanel"
      @close="showSecretsPanel = false"
      @auth-error="handleApiAuthError"
    />
  </div>
</template>

<style scoped>
.wf-catalog {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.wf-catalog__header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--fl-space-3);
  flex-wrap: wrap;
}

.wf-catalog__title {
  font-size: 20px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
  line-height: 1.25;
}

.wf-catalog__subtitle {
  margin-top: 2px;
  font-size: 13px;
  color: var(--fl-fg-muted);
}

/* 事件总线发布条 */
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
  padding: 9px 14px;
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
  gap: var(--fl-space-3);
  align-items: end;
}

.wf-event-panel__field {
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
  gap: var(--fl-space-3);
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

/* 顶部 4 格汇总指标条 */
.wf-summary-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-card);
  overflow: hidden;
}

.wf-summary-cell {
  padding: 12px 16px;
  display: flex;
  flex-direction: column;
  gap: 5px;
  border-right: 1px solid var(--fl-border-subtle);
}

.wf-summary-cell:last-child {
  border-right: none;
}

.wf-summary-cell__label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--fl-fg-muted);
  text-transform: uppercase;
  letter-spacing: 0.03em;
}

.wf-summary-cell__row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.wf-summary-cell__value {
  font-size: 20px;
  font-weight: 700;
  color: var(--fl-fg-primary);
  font-variant-numeric: tabular-nums;
  line-height: 1.15;
}

.wf-summary-cell__denom {
  font-size: 13px;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.wf-summary-cell__sub {
  font-size: 12px;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

/* 工具栏 */
.wf-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  flex-wrap: wrap;
}

.wf-toolbar__left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  flex: 1 1 auto;
}

.wf-search {
  position: relative;
  width: 240px;
  max-width: 100%;
}

.wf-search__icon {
  position: absolute;
  left: 10px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--fl-fg-muted);
  pointer-events: none;
}

.wf-search__input {
  width: 100%;
  height: 32px;
  padding: 0 10px 0 30px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-size: 13px;
  transition: border-color var(--fl-transition-fast);
}

.wf-search__input:focus {
  outline: none;
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.wf-filter-group {
  display: inline-flex;
  align-items: center;
  padding: 2px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  gap: 2px;
}

.wf-filter-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  border: none;
  border-radius: var(--fl-radius-sm);
  background: transparent;
  color: var(--fl-fg-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.wf-filter-btn:hover {
  color: var(--fl-fg-primary);
  background-color: var(--fl-bg-hover);
}

.wf-filter-btn--active {
  background-color: var(--fl-fg-primary);
  color: var(--fl-bg-surface);
  font-weight: 600;
}

.wf-filter-btn--active:hover {
  background-color: var(--fl-fg-primary);
  color: var(--fl-bg-surface);
}

.wf-filter-btn__count {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  opacity: 0.78;
}

.wf-filter-btn__count--error {
  color: var(--fl-status-error);
  opacity: 1;
}

.wf-filter-btn--active .wf-filter-btn__count--error {
  color: inherit;
}

.wf-toolbar__templates {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.wf-toolbar__templates-label {
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.wf-tpl-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 9px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.wf-tpl-pill:hover {
  border-color: var(--fl-accent);
  color: var(--fl-accent);
  background-color: var(--fl-accent-subtle);
}

/* 主数据表面板 */
.wf-table-panel {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-card);
  overflow: hidden;
}

.wf-table-wrap {
  width: 100%;
  overflow-x: auto;
}

.wf-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.wf-table thead tr {
  background-color: var(--fl-bg-subtle);
  border-bottom: 1px solid var(--fl-border-subtle);
}

.wf-table th {
  padding: 9px 14px;
  text-align: left;
  font-size: 11.5px;
  font-weight: 700;
  letter-spacing: 0.03em;
  text-transform: uppercase;
  color: var(--fl-fg-secondary);
  white-space: nowrap;
}

.wf-table td {
  padding: 12px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  vertical-align: middle;
}

.wf-table tbody tr:last-child td {
  border-bottom: none;
}

.wf-table__row {
  cursor: pointer;
  transition: background-color var(--fl-transition-fast);
}

.wf-table__row:hover {
  background-color: var(--fl-bg-hover);
}

.wf-col--right {
  text-align: right !important;
}

/* 状态点 */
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

/* 工作流名列 */
.wf-name-cell {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 180px;
}

.wf-name-cell__meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.wf-name-cell__top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.wf-name-cell__name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  white-space: nowrap;
}

.wf-name-cell__id {
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  color: var(--fl-fg-muted);
}

.wf-dsl-badge {
  padding: 0 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-accent-border);
  background-color: var(--fl-accent-subtle);
  color: var(--fl-accent);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
}

.wf-paused-badge {
  padding: 0 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-muted);
  font-size: 10px;
  font-weight: 600;
  line-height: 16px;
}

/* 流水线步骤链 */
.wf-chain {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: nowrap;
}

.wf-step-chip {
  display: inline-block;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 2px 7px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  font-weight: 500;
}

.wf-step-chip--fn {
  color: var(--fl-fg-secondary);
}

.wf-step-arrow {
  font-size: 11px;
  color: var(--fl-fg-subtle);
  font-weight: 700;
}

.wf-step-more {
  padding: 2px 5px;
  border-radius: var(--fl-radius-sm);
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-secondary);
  font-family: var(--fl-font-mono);
  font-size: 10.5px;
  font-weight: 600;
}

/* 触发器列 */
.wf-trigger-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--fl-fg-secondary);
  white-space: nowrap;
}

.wf-trigger-cell__text {
  font-family: var(--fl-font-mono);
  font-size: 12px;
  color: var(--fl-fg-primary);
}

/* 最近运行 */
.wf-lastrun {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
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

.wf-lastrun__meta {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.wf-cell-muted {
  color: var(--fl-fg-muted);
  font-size: 12.5px;
}

/* 健康条 */
.wf-health-cell {
  display: inline-flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
  min-width: 72px;
}

.wf-health-cell__nums {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  font-variant-numeric: tabular-nums;
}

.wf-health-cell__total {
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-health-cell__split {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.wf-num-ok {
  color: var(--fl-status-ok);
  font-weight: 600;
}

.wf-num-err {
  color: var(--fl-status-error);
  font-weight: 700;
}

.wf-health-bar {
  width: 68px;
  height: 4px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-bg-muted);
  overflow: hidden;
  display: flex;
}

.wf-health-bar__ok {
  height: 100%;
  background-color: var(--fl-status-ok);
}

.wf-health-bar__err {
  height: 100%;
  background-color: var(--fl-status-error);
}

/* 行操作按钮 */
.wf-row-actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
}

.wf-open-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 9px;
  border-radius: var(--fl-radius-md);
  border: 1px solid transparent;
  background: transparent;
  color: var(--fl-accent);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color var(--fl-transition-fast);
}

.wf-open-btn:hover {
  background-color: var(--fl-accent-subtle);
}

/* 空状态与模板引导卡 */
.wf-empty-box {
  padding: 40px 24px;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 10px;
}

.wf-empty-box__icon {
  width: 44px;
  height: 44px;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.wf-empty-box__title {
  font-size: 15px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-empty-box__desc {
  font-size: 13px;
  color: var(--fl-fg-muted);
  max-width: 460px;
}

.wf-starter-grid {
  margin-top: 12px;
  width: 100%;
  max-width: 780px;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.wf-starter-card {
  padding: 14px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-subtle);
  text-align: left;
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.wf-starter-card:hover {
  border-color: var(--fl-accent);
  background-color: var(--fl-bg-surface);
}

.wf-starter-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.wf-starter-card__name {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--fl-fg-primary);
}

.wf-mono-chip {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  font-family: var(--fl-font-mono);
  font-size: 10.5px;
  color: var(--fl-fg-secondary);
}

.wf-starter-card__chain {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}

.wf-starter-card__cta {
  margin-top: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 600;
  color: var(--fl-accent);
}

@media (max-width: 960px) {
  .wf-summary-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .wf-summary-cell:nth-child(2) {
    border-right: none;
  }

  .wf-summary-cell:nth-child(1),
  .wf-summary-cell:nth-child(2) {
    border-bottom: 1px solid var(--fl-border-subtle);
  }

  .wf-col--hide-md {
    display: none;
  }

  .wf-event-panel__body {
    grid-template-columns: 1fr;
  }

  .wf-starter-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 680px) {
  .wf-col--hide-sm {
    display: none;
  }
}
</style>
