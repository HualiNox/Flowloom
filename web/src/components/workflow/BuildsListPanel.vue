<script setup lang="ts">
/**
 * Buildkite 风格流水线构建历史列表（Builds List）：
 * 每行展示左侧状态色条、构建号 #runNumber、构建备注、内联步骤状态胶囊（点击步骤直达该步骤终端日志）、
 * 执行设备、触发来源、耗时与时间，并支持快速取消或重建。
 */

import {
  CheckCircle2,
  Clock,
  Loader2,
  Play,
  RefreshCw,
  RotateCcw,
  Server,
  Slash,
  Square,
  Tag,
  XCircle,
} from '@lucide/vue';
import {computed, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import type {
  ExecutionRun,
  ExecutionStatus,
  StepStatus,
} from '@/api/workflow/types';
import FlButton from '@/components/base/FlButton.vue';
import {
  formatDurationCompact,
  formatRunDateTime,
  formatRunTimestamp,
} from '@/utils/workflowTemplates';

type BuildFilterKey = 'all' | 'running' | 'passed' | 'failed';

interface Props {
  runs: ExecutionRun[];
  loading?: boolean;
  rebuildingRunId?: string | null;
  cancellingRunId?: string | null;
}

const props = withDefaults(defineProps<Props>(), {
  loading: false,
  rebuildingRunId: null,
  cancellingRunId: null,
});

const emit = defineEmits<{
  selectBuild: [runId: string, stepIndex?: number];
  newBuild: [];
  refresh: [];
  rebuild: [run: ExecutionRun];
  cancel: [runId: string];
}>();

const {t} = useI18n();
const activeFilter = ref<BuildFilterKey>('all');

// 最新构建排在最上方（按 runNumber 降序，其次 startedAt 降序）
const orderedRuns = computed<ExecutionRun[]>(() =>
  [...props.runs].sort((a, b) => {
    if (b.runNumber !== a.runNumber) {
      return b.runNumber - a.runNumber;
    }
    return b.startedAt.localeCompare(a.startedAt);
  }),
);

const runningCount = computed<number>(
  () =>
    orderedRuns.value.filter(
      (r) => r.status === 'RUNNING' || r.status === 'PENDING',
    ).length,
);

const passedCount = computed<number>(
  () => orderedRuns.value.filter((r) => r.status === 'SUCCEEDED').length,
);

const failedCount = computed<number>(
  () =>
    orderedRuns.value.filter(
      (r) => r.status === 'FAILED' || r.status === 'TIMEOUT',
    ).length,
);

const filteredRuns = computed<ExecutionRun[]>(() => {
  switch (activeFilter.value) {
    case 'running':
      return orderedRuns.value.filter(
        (r) => r.status === 'RUNNING' || r.status === 'PENDING',
      );
    case 'passed':
      return orderedRuns.value.filter((r) => r.status === 'SUCCEEDED');
    case 'failed':
      return orderedRuns.value.filter(
        (r) => r.status === 'FAILED' || r.status === 'TIMEOUT',
      );
    default:
      return orderedRuns.value;
  }
});

function statusTone(
  status: ExecutionStatus,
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

function stepTone(status: StepStatus): 'ok' | 'info' | 'error' | 'neutral' {
  switch (status) {
    case 'SUCCEEDED':
      return 'ok';
    case 'RUNNING':
      return 'info';
    case 'FAILED':
      return 'error';
    default:
      return 'neutral';
  }
}

function resolveMessage(run: ExecutionRun): string {
  const msg = run.message?.trim();
  if (msg) {
    return msg;
  }
  return t('workflows.buildkite.defaultBuildMessage', {
    source: t(`workflows.sourceLabels.${run.triggerSource}`),
  });
}

function resolveAgent(run: ExecutionRun): string {
  const host = run.agentHostname?.trim();
  const id = run.agentId?.trim();
  if (host) {
    return host;
  }
  return id ? id.slice(0, 10) : '—';
}

function isRunActive(run: ExecutionRun): boolean {
  return run.status === 'RUNNING' || run.status === 'PENDING';
}
</script>

<template>
  <div class="bk-builds">
    <div class="bk-builds__toolbar">
      <div class="bk-filter-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          :aria-selected="activeFilter === 'all'"
          class="bk-filter-tab"
          :class="{'bk-filter-tab--active': activeFilter === 'all'}"
          @click="activeFilter = 'all'"
        >
          <span>{{ t('workflows.catalog.filterAll') }}</span>
          <span class="bk-filter-tab__count">{{ orderedRuns.length }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeFilter === 'running'"
          class="bk-filter-tab"
          :class="{'bk-filter-tab--active': activeFilter === 'running'}"
          @click="activeFilter = 'running'"
        >
          <span>{{ t('workflows.buildkite.filterRunning') }}</span>
          <span class="bk-filter-tab__count">{{ runningCount }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeFilter === 'passed'"
          class="bk-filter-tab"
          :class="{'bk-filter-tab--active': activeFilter === 'passed'}"
          @click="activeFilter = 'passed'"
        >
          <span>{{ t('workflows.buildkite.filterPassed') }}</span>
          <span class="bk-filter-tab__count">{{ passedCount }}</span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeFilter === 'failed'"
          class="bk-filter-tab"
          :class="{'bk-filter-tab--active': activeFilter === 'failed'}"
          @click="activeFilter = 'failed'"
        >
          <span>{{ t('workflows.buildkite.filterFailed') }}</span>
          <span class="bk-filter-tab__count">{{ failedCount }}</span>
        </button>
      </div>

      <FlButton
        variant="secondary"
        size="sm"
        :loading="loading"
        @click="emit('refresh')"
      >
        <RefreshCw v-if="!loading" :size="13" aria-hidden="true" />
        <span>{{ t('workflows.refreshAction') }}</span>
      </FlButton>
    </div>

    <!-- 空状态 -->
    <div v-if="orderedRuns.length === 0" class="bk-builds-empty">
      <div class="bk-builds-empty__title">
        {{ t('workflows.buildkite.noBuildsTitle') }}
      </div>
      <p class="bk-builds-empty__desc">
        {{ t('workflows.buildkite.noBuildsDesc') }}
      </p>
      <FlButton variant="primary" size="sm" @click="emit('newBuild')">
        <Play :size="13" aria-hidden="true" />
        <span>{{ t('workflows.buildkite.newBuildAction') }}</span>
      </FlButton>
    </div>

    <div v-else-if="filteredRuns.length === 0" class="bk-builds-empty">
      <p class="bk-builds-empty__desc">
        {{ t('workflows.buildkite.noMatchingBuilds') }}
      </p>
      <FlButton variant="secondary" size="sm" @click="activeFilter = 'all'">
        {{ t('workflows.catalog.resetFilters') }}
      </FlButton>
    </div>

    <!-- 构建列表 -->
    <div v-else class="bk-build-list">
      <article
        v-for="run in filteredRuns"
        :key="run.runId"
        class="bk-build-row"
        :class="`bk-build-row--${statusTone(run.status)}`"
        @click="emit('selectBuild', run.runId)"
      >
        <div class="bk-build-row__main">
          <div class="bk-build-row__headline">
            <span
              class="bk-build-row__icon"
              :class="`bk-build-row__icon--${statusTone(run.status)}`"
            >
              <Loader2
                v-if="isRunActive(run)"
                :size="15"
                class="bk-spin"
                aria-hidden="true"
              />
              <CheckCircle2
                v-else-if="run.status === 'SUCCEEDED'"
                :size="15"
                aria-hidden="true"
              />
              <XCircle
                v-else-if="run.status === 'FAILED' || run.status === 'TIMEOUT'"
                :size="15"
                aria-hidden="true"
              />
              <Square v-else :size="13" aria-hidden="true" />
            </span>

            <span class="bk-build-row__num">
              #{{ run.runNumber || '—' }}
            </span>

            <span class="bk-build-row__msg">
              {{ resolveMessage(run) }}
            </span>

            <span
              class="bk-build-row__badge"
              :class="`bk-build-row__badge--${statusTone(run.status)}`"
            >
              {{ t(`workflows.statusLabels.${run.status}`) }}
            </span>
          </div>

          <!-- 内联步骤胶囊（Buildkite 经典行内步骤条） -->
          <div
            v-if="run.steps && run.steps.length > 0"
            class="bk-build-row__steps"
          >
            <button
              v-for="step in run.steps"
              :key="`${run.runId}-${step.index}`"
              type="button"
              class="bk-mini-step"
              :class="`bk-mini-step--${stepTone(step.status)}`"
              :title="`${step.name} · ${t(`workflows.steps.status.${step.status}`)} · ${formatDurationCompact(step.durationMs)}`"
              @click.stop="emit('selectBuild', run.runId, step.index)"
            >
              <Loader2
                v-if="step.status === 'RUNNING'"
                :size="11"
                class="bk-spin"
                aria-hidden="true"
              />
              <CheckCircle2
                v-else-if="step.status === 'SUCCEEDED'"
                :size="11"
                aria-hidden="true"
              />
              <XCircle
                v-else-if="step.status === 'FAILED'"
                :size="11"
                aria-hidden="true"
              />
              <Slash
                v-else-if="step.status === 'SKIPPED'"
                :size="10"
                aria-hidden="true"
              />
              <Square v-else :size="10" aria-hidden="true" />
              <span>{{ step.name }}</span>
            </button>
          </div>

          <p v-if="run.errorMessage" class="bk-build-row__error">
            {{ run.errorMessage }}
          </p>
        </div>

        <div class="bk-build-row__meta">
          <span
            v-if="run.agentTags && run.agentTags.length > 0"
            class="bk-meta-chip bk-meta-chip--queue"
            :title="run.agentTags.join(', ')"
          >
            <Tag :size="11" aria-hidden="true" />
            <span class="bk-mono">{{ run.agentTags.join(', ') }}</span>
          </span>

          <span class="bk-meta-chip" :title="run.agentId || undefined">
            <Server :size="12" aria-hidden="true" />
            <span class="bk-mono">{{ resolveAgent(run) }}</span>
          </span>

          <span class="bk-meta-chip">
            <span>{{ t(`workflows.sourceLabels.${run.triggerSource}`) }}</span>
          </span>

          <span class="bk-meta-chip bk-mono">
            <Clock :size="12" aria-hidden="true" />
            <span>{{ formatDurationCompact(run.durationMs) }}</span>
          </span>

          <span
            class="bk-meta-time"
            :title="formatRunDateTime(run.startedAt)"
          >
            {{ formatRunTimestamp(run.startedAt) }}
          </span>

          <div class="bk-build-row__actions" @click.stop>
            <button
              v-if="isRunActive(run)"
              type="button"
              class="bk-row-action bk-row-action--danger"
              :disabled="cancellingRunId === run.runId"
              :title="t('workflows.actions.cancelRun')"
              @click="emit('cancel', run.runId)"
            >
              <Square :size="12" aria-hidden="true" />
            </button>

            <button
              v-else
              type="button"
              class="bk-row-action"
              :disabled="rebuildingRunId === run.runId"
              :title="t('workflows.buildkite.rebuildAction')"
              @click="emit('rebuild', run)"
            >
              <RotateCcw :size="13" aria-hidden="true" />
            </button>
          </div>
        </div>
      </article>
    </div>
  </div>
</template>

<style scoped>
.bk-builds {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.bk-builds__toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.bk-filter-tabs {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
}

.bk-filter-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: var(--fl-radius-sm);
  border: none;
  background: transparent;
  color: var(--fl-fg-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition:
    background var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.bk-filter-tab:hover {
  color: var(--fl-fg-primary);
}

.bk-filter-tab--active {
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  box-shadow: var(--fl-shadow-card);
}

.bk-filter-tab__count {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-builds-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 44px 20px;
  border: 1px dashed var(--fl-border-default);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  text-align: center;
}

.bk-builds-empty__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.bk-builds-empty__desc {
  margin: 0 0 6px;
  font-size: 12px;
  color: var(--fl-fg-muted);
  max-width: 420px;
}

.bk-build-list {
  display: flex;
  flex-direction: column;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  overflow: hidden;
  box-shadow: var(--fl-shadow-card);
}

.bk-build-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 16px;
  border-left: 3px solid transparent;
  border-bottom: 1px solid var(--fl-border-subtle);
  cursor: pointer;
  transition: background var(--fl-transition-fast);
}

.bk-build-row:last-child {
  border-bottom: none;
}

.bk-build-row:hover {
  background: var(--fl-bg-hover);
}

.bk-build-row--ok {
  border-left-color: var(--fl-status-ok);
}

.bk-build-row--error {
  border-left-color: var(--fl-status-error);
}

.bk-build-row--info {
  border-left-color: var(--fl-status-info);
}

.bk-build-row--neutral {
  border-left-color: var(--fl-status-neutral);
}

.bk-build-row__main {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  flex: 1;
}

.bk-build-row__headline {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.bk-build-row__icon {
  display: inline-flex;
  align-items: center;
  flex-shrink: 0;
}

.bk-build-row__icon--ok {
  color: var(--fl-status-ok);
}

.bk-build-row__icon--error {
  color: var(--fl-status-error);
}

.bk-build-row__icon--info {
  color: var(--fl-status-info);
}

.bk-build-row__icon--neutral {
  color: var(--fl-status-neutral);
}

.bk-build-row__num {
  font-family: var(--fl-font-mono);
  font-size: 13px;
  font-weight: 700;
  color: var(--fl-fg-primary);
  flex-shrink: 0;
}

.bk-build-row__msg {
  font-size: 13px;
  font-weight: 500;
  color: var(--fl-fg-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-build-row__badge {
  padding: 1px 7px;
  border-radius: var(--fl-radius-full);
  font-size: 11px;
  font-weight: 500;
  flex-shrink: 0;
}

.bk-build-row__badge--ok {
  background: var(--fl-status-ok-bg);
  color: var(--fl-status-ok);
}

.bk-build-row__badge--error {
  background: var(--fl-status-error-bg);
  color: var(--fl-status-error);
}

.bk-build-row__badge--info {
  background: var(--fl-status-info-bg);
  color: var(--fl-status-info);
}

.bk-build-row__badge--neutral {
  background: var(--fl-bg-subtle);
  color: var(--fl-status-neutral);
}

.bk-build-row__steps {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  padding-left: 23px;
}

.bk-mini-step {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background var(--fl-transition-fast);
}

.bk-mini-step:hover {
  filter: brightness(0.96);
}

.bk-mini-step--ok {
  border-color: var(--fl-status-ok-border);
  background: var(--fl-status-ok-bg);
  color: var(--fl-status-ok);
}

.bk-mini-step--error {
  border-color: var(--fl-status-error-border);
  background: var(--fl-status-error-bg);
  color: var(--fl-status-error);
}

.bk-mini-step--info {
  border-color: var(--fl-status-info-border);
  background: var(--fl-status-info-bg);
  color: var(--fl-status-info);
}

.bk-build-row__error {
  margin: 0;
  padding-left: 23px;
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-status-error);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-build-row__meta {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-shrink: 0;
}

.bk-meta-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--fl-fg-secondary);
}

.bk-meta-time {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
  min-width: 68px;
  text-align: right;
}

.bk-mono {
  font-family: var(--fl-font-mono);
  font-variant-numeric: tabular-nums;
}

.bk-build-row__actions {
  display: inline-flex;
  align-items: center;
}

.bk-row-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  cursor: pointer;
  transition:
    background var(--fl-transition-fast),
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.bk-row-action:hover:not(:disabled) {
  background: var(--fl-bg-subtle);
  border-color: var(--fl-border-default);
  color: var(--fl-fg-primary);
}

.bk-row-action--danger:hover:not(:disabled) {
  background: var(--fl-status-error-bg);
  border-color: var(--fl-status-error-border);
  color: var(--fl-status-error);
}

.bk-row-action:disabled {
  opacity: 0.45;
  cursor: not-allowed;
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

@media (max-width: 900px) {
  .bk-build-row {
    flex-direction: column;
    align-items: stretch;
  }

  .bk-build-row__meta {
    justify-content: space-between;
    padding-left: 23px;
    flex-wrap: wrap;
  }
}

.bk-meta-chip--queue {
  color: var(--fl-accent);
}
</style>
