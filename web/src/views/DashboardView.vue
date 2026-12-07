<script setup lang="ts">
/**
 * 控制台实时运营概览视图。
 * 采用 Tailscale / Cloudflare / GitHub 风格的高密度细边框布局：
 * 顶部单条 4 格汇总指标条 + 已连接设备数据表 + 工作流运行状态表。
 */

import {ArrowRight, Plus, RefreshCw} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {listAgents} from '@/api/agent/agentApi';
import {AGENT_TRANSPORT, type AgentItem} from '@/api/agent/types';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import type {
  ExecutionStatus,
  WorkflowSummary,
  WorkflowTriggerDto,
} from '@/api/workflow/types';
import {listWorkflows} from '@/api/workflow/workflowApi';
import AgentOsIcon from '@/components/agent/AgentOsIcon.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import {useAgentsCache} from '@/composables/useAgentsCache';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {
  calculateUsagePercent,
  formatAgentPlatform,
  formatAgentVersion,
  formatFuzzyRelativeTime,
  isAgentItemOnline,
  parseAgentTags,
  resolveAgentDisplayName,
} from '@/utils/agentDisplay';

const {t, locale} = useI18n();
const router = useRouter();
const {isInitialized, refreshStatus, clearLocalSession} =
  useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();
const {cachedAgents, hasLoadedList, cacheAgentList} = useAgentsCache();

const agents = ref<AgentItem[]>([...cachedAgents.value]);
const workflows = ref<WorkflowSummary[]>([]);
const loadingDevices = ref<boolean>(!hasLoadedList.value);
const loadingWorkflows = ref<boolean>(true);
const refreshing = ref<boolean>(false);
const errorMessage = ref<string | null>(null);
const nowMs = ref<number>(Date.now());

let abortController: AbortController | null = null;
let clockTimer: ReturnType<typeof setInterval> | null = null;

const onlineDevicesCount = computed<number>(() =>
  agents.value.filter((agent) => isAgentItemOnline(agent, nowMs.value)).length,
);

const enabledWorkflowsCount = computed<number>(() =>
  workflows.value.filter((item) => item.definition.enabled).length,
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

const successRateText = computed<string>(() => {
  const finished = succeededRunsCount.value + failedRunsCount.value;
  if (finished === 0) {
    return '—';
  }
  const pct = (succeededRunsCount.value / finished) * 100;
  return `${pct.toFixed(pct === 100 ? 0 : 1)}%`;
});

const displayedAgents = computed<AgentItem[]>(() => {
  return [...agents.value]
    .sort((a, b) => {
      const aOnline = isAgentItemOnline(a, nowMs.value) ? 1 : 0;
      const bOnline = isAgentItemOnline(b, nowMs.value) ? 1 : 0;
      if (aOnline !== bOnline) {
        return bOnline - aOnline;
      }
      const aName = resolveAgentDisplayName(a, a.id);
      const bName = resolveAgentDisplayName(b, b.id);
      return aName.localeCompare(bName);
    })
    .slice(0, 8);
});

const displayedWorkflows = computed<WorkflowSummary[]>(() => {
  return [...workflows.value]
    .sort((a, b) => {
      if (b.snapshot.activeRuns !== a.snapshot.activeRuns) {
        return b.snapshot.activeRuns - a.snapshot.activeRuns;
      }
      if (a.definition.enabled !== b.definition.enabled) {
        return a.definition.enabled ? -1 : 1;
      }
      return b.snapshot.totalRuns - a.snapshot.totalRuns;
    })
    .slice(0, 8);
});

function resolveErrorMessage(error: unknown): string {
  if (!(error instanceof ApiRequestError)) {
    return t('dashboard.overview.refreshError');
  }
  if (error.isNetworkError) {
    return t('login.networkError');
  }
  return error.message || t('dashboard.overview.refreshError');
}

async function handleAuthOrBootstrapError(error: unknown): Promise<boolean> {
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

function checkOnline(agent: AgentItem): boolean {
  return isAgentItemOnline(agent, nowMs.value);
}

function getCpuPercent(agent: AgentItem): number {
  const value = agent.snapshot?.cpuUsagePercent ?? 0;
  return Number.isFinite(value) ? Math.min(100, Math.max(0, value)) : 0;
}

function getMemPercent(agent: AgentItem): number {
  return calculateUsagePercent(
    agent.snapshot?.memoryUsedBytes,
    agent.snapshot?.memoryTotalBytes,
  );
}

function usageToneClass(percent: number): string {
  if (percent >= 90) {
    return 'ov-meter__fill--error';
  }
  if (percent >= 75) {
    return 'ov-meter__fill--warn';
  }
  return '';
}

function formatHeartbeat(timestamp: string | null): string {
  return formatFuzzyRelativeTime(timestamp, locale.value, nowMs.value, {
    noActivity: t('deviceDetail.noActivity'),
    unknownTime: t('deviceDetail.unknownTime'),
    fewSecondsAgo: t('deviceDetail.fewSecondsAgo'),
    fewMinutesAgo: t('deviceDetail.fewMinutesAgo'),
  });
}

function formatTrigger(trigger: WorkflowTriggerDto): string {
  switch (trigger.type) {
    case 'INTERVAL':
      return trigger.everyMs ? `every ${trigger.everyMs}ms` : 'INTERVAL';
    case 'CRON':
      return trigger.cronExpression || 'CRON';
    case 'EVENT':
      return trigger.eventType ? `on:${trigger.eventType}` : 'EVENT';
    default:
      return 'MANUAL';
  }
}

function formatDuration(ms?: number | null): string {
  if (ms === null || ms === undefined) {
    return '—';
  }
  if (ms < 1000) {
    return `${ms}ms`;
  }
  return `${(ms / 1000).toFixed(2)}s`;
}

function statusDotClass(status: ExecutionStatus): string {
  switch (status) {
    case 'SUCCEEDED':
      return 'ov-dot--ok';
    case 'RUNNING':
    case 'PENDING':
      return 'ov-dot--info';
    case 'FAILED':
    case 'TIMEOUT':
      return 'ov-dot--error';
    default:
      return 'ov-dot--neutral';
  }
}

async function loadOverviewData(includeStatus: boolean): Promise<void> {
  abortController?.abort();
  abortController = new AbortController();
  const signal = abortController.signal;

  if (includeStatus) {
    refreshing.value = true;
  }
  errorMessage.value = null;

  try {
    if (includeStatus) {
      await refreshStatus();
      if (!isInitialized.value) {
        await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
        return;
      }
    }

    const [agentsResult, workflowsResult] = await Promise.allSettled([
      listAgents(signal),
      listWorkflows(signal),
    ]);

    if (signal.aborted) {
      return;
    }

    if (agentsResult.status === 'fulfilled') {
      agents.value = [...agentsResult.value.agents];
      cacheAgentList(agentsResult.value.agents);
    } else {
      if (await handleAuthOrBootstrapError(agentsResult.reason)) {
        return;
      }
      if (!errorMessage.value) {
        errorMessage.value = resolveErrorMessage(agentsResult.reason);
      }
    }

    if (workflowsResult.status === 'fulfilled') {
      workflows.value = [...workflowsResult.value.items];
    } else {
      if (await handleAuthOrBootstrapError(workflowsResult.reason)) {
        return;
      }
      if (!errorMessage.value) {
        errorMessage.value = resolveErrorMessage(workflowsResult.reason);
      }
    }
  } catch (error) {
    if (signal.aborted) {
      return;
    }
    if (await handleAuthOrBootstrapError(error)) {
      return;
    }
    errorMessage.value = resolveErrorMessage(error);
  } finally {
    if (!signal.aborted) {
      loadingDevices.value = false;
      loadingWorkflows.value = false;
      refreshing.value = false;
      nowMs.value = Date.now();
    }
  }
}

async function handleRefreshStatus(): Promise<void> {
  if (refreshing.value) {
    return;
  }
  await loadOverviewData(true);
}

async function openDevice(agentId: string): Promise<void> {
  await router.push({name: ROUTE_NAMES.DEVICE_DETAIL, params: {agentId}});
}

async function openDevices(): Promise<void> {
  await router.push({name: ROUTE_NAMES.DEVICES});
}

async function openWorkflows(): Promise<void> {
  await router.push({name: ROUTE_NAMES.WORKFLOWS});
}

async function openWorkflowDetail(workflowId: string): Promise<void> {
  await router.push({name: ROUTE_NAMES.WORKFLOW_DETAIL, params: {workflowId}});
}

async function openNewWorkflow(): Promise<void> {
  await router.push({name: ROUTE_NAMES.WORKFLOW_NEW});
}

onMounted(() => {
  void loadOverviewData(false);
  clockTimer = setInterval(() => {
    nowMs.value = Date.now();
  }, 15_000);
});

onUnmounted(() => {
  abortController?.abort();
  if (clockTimer !== null) {
    clearInterval(clockTimer);
    clockTimer = null;
  }
});
</script>

<template>
  <div class="dashboard-view">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="secondary"
        size="sm"
        :loading="refreshing"
        :disabled="loggingOut"
        @click="handleRefreshStatus"
      >
        <RefreshCw v-if="!refreshing" :size="13" aria-hidden="true" />
        <span>{{ t('session.refresh') }}</span>
      </FlButton>
    </Teleport>

    <header class="dashboard-view__header">
      <h1 class="dashboard-view__title">
        {{ t('dashboard.overview.title') }}
      </h1>

    </header>

    <Transition name="fl-fade-slide">
      <FlAlert v-if="errorMessage" variant="error">
        {{ errorMessage }}
      </FlAlert>
    </Transition>

    <!-- 顶部单条 4 格细边框汇总指标条 -->
    <section class="ov-summary-strip" aria-label="Metrics summary">
      <div class="ov-summary-cell">
        <span class="ov-summary-cell__label">
          {{ t('dashboard.metrics.onlineDevices') }}
        </span>
        <div class="ov-summary-cell__row">
          <span
            :class="[
              'ov-dot',
              onlineDevicesCount > 0 ? 'ov-dot--ok' : 'ov-dot--neutral',
            ]"
            aria-hidden="true"
          />
          <span class="ov-summary-cell__value">
            {{ onlineDevicesCount }}
            <span class="ov-summary-cell__denom">/ {{ agents.length }}</span>
          </span>
        </div>
      </div>

      <div class="ov-summary-cell">
        <span class="ov-summary-cell__label">
          {{ t('dashboard.metrics.enabledWorkflows') }}
        </span>
        <div class="ov-summary-cell__row">
          <span class="ov-summary-cell__value">
            {{ enabledWorkflowsCount }}
            <span class="ov-summary-cell__denom">/ {{ workflows.length }}</span>
          </span>
          <span v-if="activeRunsCount > 0" class="ov-summary-cell__tag">
            <span class="ov-dot ov-dot--info" aria-hidden="true" />
            {{
              t('dashboard.metrics.activeRunsSuffix', {count: activeRunsCount})
            }}
          </span>
        </div>
      </div>

      <div class="ov-summary-cell">
        <span class="ov-summary-cell__label">
          {{ t('dashboard.metrics.totalRuns') }}
        </span>
        <div class="ov-summary-cell__row">
          <span class="ov-summary-cell__value">{{ totalRunsCount }}</span>
        </div>
      </div>

      <div class="ov-summary-cell">
        <span class="ov-summary-cell__label">
          {{ t('dashboard.metrics.successRate') }}
        </span>
        <div class="ov-summary-cell__row">
          <span class="ov-summary-cell__value">{{ successRateText }}</span>
          <span class="ov-summary-cell__sub">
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

    <!-- 已连接设备表 -->
    <section class="ov-panel">
      <div class="ov-panel__header">
        <div class="ov-panel__title-wrap">
          <h2 class="ov-panel__title">
            {{ t('dashboard.devicesPanel.title') }}
          </h2>
          <span class="ov-panel__count">{{ agents.length }}</span>
        </div>

        <button type="button" class="ov-panel__link" @click="openDevices">
          <span>{{ t('dashboard.devicesPanel.viewAll') }}</span>
          <ArrowRight :size="13" aria-hidden="true" />
        </button>
      </div>

      <div v-if="loadingDevices && agents.length === 0" class="ov-panel__empty">
        {{ t('dashboard.devicesPanel.loading') }}
      </div>

      <div v-else-if="agents.length === 0" class="ov-panel__empty">
        <span>{{ t('dashboard.devicesPanel.empty') }}</span>
        <FlButton variant="secondary" size="sm" @click="openDevices">
          <Plus :size="13" aria-hidden="true" />
          <span>{{ t('dashboard.devicesPanel.addAction') }}</span>
        </FlButton>
      </div>

      <div v-else class="ov-table-wrap">
        <table class="ov-table">
          <thead>
            <tr>
              <th>{{ t('dashboard.devicesPanel.colDevice') }}</th>
              <th>{{ t('dashboard.devicesPanel.colStatus') }}</th>
              <th class="ov-col--hide-sm">
                {{ t('dashboard.devicesPanel.colPlatform') }}
              </th>
              <th class="ov-col--hide-md">
                {{ t('dashboard.devicesPanel.colResources') }}
              </th>
              <th class="ov-col--right">
                {{ t('dashboard.devicesPanel.colHeartbeat') }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="agent in displayedAgents"
              :key="agent.id"
              class="ov-table__row"
              @click="openDevice(agent.id)"
            >
              <td>
                <div class="ov-device-cell">
                  <span class="ov-device-cell__icon" aria-hidden="true">
                    <AgentOsIcon :os="agent.os" :size="14" />
                  </span>
                  <span class="ov-device-cell__name">
                    {{
                      resolveAgentDisplayName(
                        agent,
                        t('devices.list.unnamedDevice'),
                      )
                    }}
                  </span>
                  <span
                    v-for="tag in parseAgentTags(agent.tag).slice(0, 2)"
                    :key="tag"
                    class="ov-tag"
                  >
                    {{ tag }}
                  </span>
                </div>
              </td>
              <td>
                <div class="ov-status-cell">
                  <span
                    :class="[
                      'ov-dot',
                      checkOnline(agent) ? 'ov-dot--ok' : 'ov-dot--neutral',
                    ]"
                    aria-hidden="true"
                  />
                  <span>
                    {{
                      checkOnline(agent)
                        ? t('devices.list.online')
                        : t('devices.list.offline')
                    }}
                  </span>
                  <code
                    v-if="
                      checkOnline(agent) &&
                      agent.transport &&
                      agent.transport !== AGENT_TRANSPORT.OFFLINE
                    "
                    class="ov-mono-tag"
                  >
                    {{ agent.transport }}
                  </code>
                </div>
              </td>
              <td class="ov-col--hide-sm ov-cell--muted">
                <span>
                  {{ formatAgentPlatform(agent.os, agent.arch) || '—' }}
                </span>
                <span
                  v-if="formatAgentVersion(agent.agentVersion)"
                  class="ov-cell__sep"
                >
                  · {{ formatAgentVersion(agent.agentVersion) }}
                </span>
              </td>
              <td class="ov-col--hide-md">
                <div v-if="agent.snapshot" class="ov-resources">
                  <span class="ov-meter">
                    <span class="ov-meter__label">
                      {{ t('dashboard.devicesPanel.cpuShort') }}
                    </span>
                    <span class="ov-meter__track">
                      <span
                        :class="[
                          'ov-meter__fill',
                          usageToneClass(getCpuPercent(agent)),
                        ]"
                        :style="{width: `${getCpuPercent(agent)}%`}"
                      />
                    </span>
                    <span class="ov-meter__num">
                      {{ getCpuPercent(agent).toFixed(0) }}%
                    </span>
                  </span>

                  <span class="ov-meter">
                    <span class="ov-meter__label">
                      {{ t('dashboard.devicesPanel.memShort') }}
                    </span>
                    <span class="ov-meter__track">
                      <span
                        :class="[
                          'ov-meter__fill',
                          usageToneClass(getMemPercent(agent)),
                        ]"
                        :style="{width: `${getMemPercent(agent)}%`}"
                      />
                    </span>
                    <span class="ov-meter__num">
                      {{ getMemPercent(agent).toFixed(0) }}%
                    </span>
                  </span>
                </div>
                <span v-else class="ov-cell--muted">—</span>
              </td>
              <td class="ov-col--right ov-cell--muted ov-cell--tabular">
                {{ formatHeartbeat(agent.lastHeartbeatAt) }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 工作流运行状态表 -->
    <section class="ov-panel">
      <div class="ov-panel__header">
        <div class="ov-panel__title-wrap">
          <h2 class="ov-panel__title">
            {{ t('dashboard.workflowsPanel.title') }}
          </h2>
          <span class="ov-panel__count">{{ workflows.length }}</span>
        </div>

        <button type="button" class="ov-panel__link" @click="openWorkflows">
          <span>{{ t('dashboard.workflowsPanel.openStudio') }}</span>
          <ArrowRight :size="13" aria-hidden="true" />
        </button>
      </div>

      <div
        v-if="loadingWorkflows && workflows.length === 0"
        class="ov-panel__empty"
      >
        {{ t('dashboard.workflowsPanel.loading') }}
      </div>

      <div v-else-if="workflows.length === 0" class="ov-panel__empty">
        <span>{{ t('dashboard.workflowsPanel.empty') }}</span>
        <FlButton variant="secondary" size="sm" @click="openNewWorkflow">
          <Plus :size="13" aria-hidden="true" />
          <span>{{ t('dashboard.workflowsPanel.createAction') }}</span>
        </FlButton>
      </div>

      <div v-else class="ov-table-wrap">
        <table class="ov-table">
          <thead>
            <tr>
              <th>{{ t('dashboard.workflowsPanel.colWorkflow') }}</th>
              <th class="ov-col--hide-sm">
                {{ t('dashboard.workflowsPanel.colTrigger') }}
              </th>
              <th>{{ t('dashboard.workflowsPanel.colLatestRun') }}</th>
              <th class="ov-col--right">
                {{ t('dashboard.workflowsPanel.colRuns') }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="item in displayedWorkflows"
              :key="item.definition.id"
              class="ov-table__row"
              @click="openWorkflowDetail(item.definition.id)"
            >
              <td>
                <div class="ov-wf-cell">
                  <span
                    :class="[
                      'ov-dot',
                      item.snapshot.activeRuns > 0
                        ? 'ov-dot--info'
                        : item.definition.enabled
                          ? 'ov-dot--ok'
                          : 'ov-dot--neutral',
                    ]"
                    aria-hidden="true"
                  />
                  <span class="ov-wf-cell__name">
                    {{ item.definition.name }}
                  </span>
                  <code class="ov-wf-cell__id">{{ item.definition.id }}</code>
                </div>
              </td>
              <td class="ov-col--hide-sm">
                <code class="ov-mono-tag">
                  {{ formatTrigger(item.definition.trigger) }}
                </code>
              </td>
              <td>
                <div v-if="item.snapshot.lastRun" class="ov-status-cell">
                  <span
                    :class="[
                      'ov-dot',
                      statusDotClass(item.snapshot.lastRun.status),
                    ]"
                    aria-hidden="true"
                  />
                  <span>
                    {{
                      t(`workflows.statusLabels.${item.snapshot.lastRun.status}`)
                    }}
                  </span>
                  <span class="ov-cell--muted ov-cell--mono">
                    {{ formatDuration(item.snapshot.lastRun.durationMs) }}
                  </span>
                  <span
                    v-if="
                      item.snapshot.lastRun.steps &&
                      item.snapshot.lastRun.steps.length > 0
                    "
                    class="ov-tag"
                  >
                    {{
                      t('workflows.steps.summaryCount', {
                        count: item.snapshot.lastRun.steps.length,
                      })
                    }}
                  </span>
                </div>
                <span v-else class="ov-cell--muted">
                  {{ t('dashboard.workflowsPanel.neverRun') }}
                </span>
              </td>
              <td class="ov-col--right ov-cell--tabular">
                <span class="ov-runs-total">{{ item.snapshot.totalRuns }}</span>
                <span
                  v-if="item.snapshot.totalRuns > 0"
                  class="ov-runs-detail"
                >
                  ({{ item.snapshot.succeededRuns }} /
                  <span
                    :class="{'ov-runs-fail': item.snapshot.failedRuns > 0}"
                  >
                    {{ item.snapshot.failedRuns }}
                  </span>
                  )
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

  </div>
</template>

<style scoped>
.dashboard-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.dashboard-view__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  flex-wrap: wrap;
}

.dashboard-view__title {
  font-size: 1.125rem;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

/* 通用 6px 状态圆点 */
.ov-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  flex-shrink: 0;
}

.ov-dot--ok {
  background-color: var(--fl-status-ok);
}

.ov-dot--info {
  background-color: var(--fl-status-info);
}

.ov-dot--warn {
  background-color: var(--fl-status-warn);
}

.ov-dot--error {
  background-color: var(--fl-status-error);
}

.ov-dot--neutral {
  background-color: var(--fl-status-neutral);
  opacity: 0.55;
}

/* 单条细边框 4 格汇总指标条 */
.ov-summary-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  overflow: hidden;
}

.ov-summary-cell {
  padding: 12px 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.ov-summary-cell + .ov-summary-cell {
  border-left: 1px solid var(--fl-border-subtle);
}

.ov-summary-cell__label {
  font-size: 0.71875rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.ov-summary-cell__row {
  display: flex;
  align-items: baseline;
  gap: 7px;
  flex-wrap: wrap;
}

.ov-summary-cell__value {
  font-size: 1.1875rem;
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.25;
  font-variant-numeric: tabular-nums;
  color: var(--fl-fg-primary);
}

.ov-summary-cell__denom {
  font-size: 0.8125rem;
  font-weight: 400;
  color: var(--fl-fg-muted);
}

.ov-summary-cell__sub {
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

.ov-summary-cell__tag {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 0.71875rem;
  color: var(--fl-status-info);
  font-weight: 500;
}

/* 表格面板 */
.ov-panel {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-surface);
  overflow: hidden;
}

.ov-panel__header {
  height: 2.375rem;
  padding: 0 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
}

.ov-panel__title-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.ov-panel__title {
  font-size: 0.78125rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.ov-panel__count {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-bg-muted);
  font-size: 0.6875rem;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  color: var(--fl-fg-secondary);
}

.ov-panel__link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-accent);
  cursor: pointer;
}

.ov-panel__link:hover {
  color: var(--fl-accent-hover);
  text-decoration: underline;
}

.ov-panel__empty {
  padding: 24px 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  font-size: 0.78125rem;
  color: var(--fl-fg-muted);
}

.ov-table-wrap {
  width: 100%;
  overflow-x: auto;
}

.ov-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.78125rem;
}

.ov-table th {
  padding: 7px 14px;
  text-align: left;
  font-size: 0.71875rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  white-space: nowrap;
}

.ov-table td {
  padding: 9px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  color: var(--fl-fg-primary);
  vertical-align: middle;
  white-space: nowrap;
}

.ov-table tbody tr:last-child td {
  border-bottom: none;
}

.ov-table__row {
  cursor: pointer;
  transition: background-color var(--fl-transition-fast);
}

.ov-table__row:hover {
  background-color: var(--fl-bg-hover);
}

.ov-col--right {
  text-align: right;
}

.ov-cell--muted {
  color: var(--fl-fg-secondary);
}

.ov-cell--tabular {
  font-variant-numeric: tabular-nums;
}

.ov-cell--mono {
  font-family: var(--fl-font-mono);
  font-size: 0.71875rem;
}

.ov-cell__sep {
  color: var(--fl-fg-muted);
}

.ov-device-cell,
.ov-wf-cell,
.ov-status-cell {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.ov-device-cell__icon {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-secondary);
  flex-shrink: 0;
}

.ov-device-cell__name,
.ov-wf-cell__name {
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.ov-wf-cell__id {
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
}

.ov-tag {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-size: 0.6875rem;
  color: var(--fl-fg-secondary);
}

.ov-mono-tag {
  padding: 1px 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  color: var(--fl-fg-secondary);
}

/* 行内资源微进度条 */
.ov-resources {
  display: inline-flex;
  align-items: center;
  gap: 14px;
}

.ov-meter {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.ov-meter__label {
  font-size: 0.65625rem;
  font-family: var(--fl-font-mono);
  color: var(--fl-fg-muted);
}

.ov-meter__track {
  width: 44px;
  height: 3px;
  border-radius: 2px;
  background-color: var(--fl-bg-muted);
  overflow: hidden;
}

.ov-meter__fill {
  display: block;
  height: 100%;
  background-color: var(--fl-fg-secondary);
  border-radius: 2px;
}

.ov-meter__fill--warn {
  background-color: var(--fl-status-warn);
}

.ov-meter__fill--error {
  background-color: var(--fl-status-error);
}

.ov-meter__num {
  width: 30px;
  font-family: var(--fl-font-mono);
  font-size: 0.71875rem;
  color: var(--fl-fg-secondary);
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.ov-runs-total {
  font-family: var(--fl-font-mono);
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.ov-runs-detail {
  margin-left: 5px;
  font-family: var(--fl-font-mono);
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
}

.ov-runs-fail {
  color: var(--fl-status-error);
  font-weight: 500;
}


@media (max-width: 900px) {
  .ov-summary-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .ov-summary-cell:nth-child(3) {
    border-left: none;
    border-top: 1px solid var(--fl-border-subtle);
  }

  .ov-summary-cell:nth-child(4) {
    border-top: 1px solid var(--fl-border-subtle);
  }

  .ov-col--hide-md {
    display: none;
  }
}

@media (max-width: 640px) {
  .ov-col--hide-sm {
    display: none;
  }
}
</style>
