<script setup lang="ts">
/**
 * 工作流可视化拓扑流程图组件（Trigger → Steps → Output / onError）。
 * 将声明式工作流定义与实时执行轨迹（StepTrace）融合展示为交互式流水线节点图，
 * 支持点击节点查看该步骤输入输出与错误详情，让工作流具备真正的平台级编排与可观测体验。
 */

import {
  AlertCircle,
  CalendarClock,
  CheckCircle2,
  CircleDot,
  Clock,
  Code2,
  Flag,
  Loader2,
  Play,
  Radio,
  RotateCw,
  ShieldAlert,
  Slash,
} from '@lucide/vue';
import {computed} from 'vue';
import {useI18n} from 'vue-i18n';
import type {
  ExecutionRun,
  OverlapPolicy,
  StepTrace,
  WorkflowTriggerDto,
} from '@/api/workflow/types';
import {
  formatDurationCompact,
  formatTriggerLabel,
  getExecutionStatusTone,
  type ParsedStepOutline,
} from '@/utils/workflowTemplates';

interface PipelineNodeViewModel {
  key: string;
  index: number;
  name: string;
  isSingleRun: boolean;
  hasRetry: boolean;
  hasWhen: boolean;
  hasTimeout: boolean;
  continueOnError: boolean;
  trace: StepTrace | null;
}

const props = defineProps<{
  trigger: WorkflowTriggerDto;
  overlapPolicy: OverlapPolicy;
  enabled: boolean;
  steps: readonly ParsedStepOutline[];
  hasOnError?: boolean;
  run?: ExecutionRun | null;
  selectedStepKey?: string | null;
}>();

const emit = defineEmits<{
  selectStep: [stepKey: string | null];
  openCode: [];
}>();

const {t} = useI18n();

const nodes = computed<PipelineNodeViewModel[]>(() => {
  const runSteps = props.run?.steps ?? [];

  if (props.steps.length > 0) {
    return props.steps.map((step, index) => {
      const matchedTrace =
        runSteps.find((tr) => tr.name === step.name && tr.index === index) ??
        runSteps.find((tr) => tr.name === step.name) ??
        null;
      return {
        key: `${index}:${step.name}`,
        index,
        name: step.name,
        isSingleRun: false,
        hasRetry: step.hasRetry,
        hasWhen: step.hasWhen,
        hasTimeout: step.hasTimeout,
        continueOnError: step.continueOnError,
        trace: matchedTrace,
      };
    });
  }

  if (runSteps.length > 0) {
    return runSteps.map((tr) => ({
      key: `${tr.index}:${tr.name}`,
      index: tr.index,
      name: tr.name,
      isSingleRun: false,
      hasRetry: tr.attempts > 1,
      hasWhen: false,
      hasTimeout: false,
      continueOnError: false,
      trace: tr,
    }));
  }

  // 单函数 run(ctx) 模式也渲染为清晰执行节点
  const syntheticTrace: StepTrace | null = props.run
    ? {
        index: 0,
        name: 'run(ctx)',
        status:
          props.run.status === 'SUCCEEDED'
            ? 'SUCCEEDED'
            : props.run.status === 'RUNNING' || props.run.status === 'PENDING'
              ? 'RUNNING'
              : props.run.status === 'CANCELLED'
                ? 'CANCELLED'
                : 'FAILED',
        startedAt: props.run.startedAt,
        finishedAt: props.run.finishedAt,
        durationMs: props.run.durationMs,
        attempts: 1,
        errorMessage: props.run.errorMessage,
      }
    : null;

  return [
    {
      key: '0:run',
      index: 0,
      name: 'run(ctx)',
      isSingleRun: true,
      hasRetry: false,
      hasWhen: false,
      hasTimeout: false,
      continueOnError: false,
      trace: syntheticTrace,
    },
  ];
});

const maxStepDurationMs = computed<number>(() => {
  const total = props.run?.durationMs ?? 0;
  const maxStep = nodes.value.reduce(
    (max, n) => Math.max(max, n.trace?.durationMs ?? 0),
    0,
  );
  return Math.max(total, maxStep, 1);
});

function nodeStatusClass(node: PipelineNodeViewModel): string {
  if (!node.trace) {
    return 'wf-node--idle';
  }
  return `wf-node--${node.trace.status.toLowerCase()}`;
}

function connectorClass(targetNode: PipelineNodeViewModel | null): string {
  if (!targetNode?.trace) {
    return 'wf-edge--idle';
  }
  switch (targetNode.trace.status) {
    case 'RUNNING':
      return 'wf-edge--running';
    case 'SUCCEEDED':
      return 'wf-edge--ok';
    case 'FAILED':
      return 'wf-edge--error';
    default:
      return 'wf-edge--idle';
  }
}

function durationBarWidth(ms?: number | null): string {
  if (!ms || ms <= 0) {
    return '0%';
  }
  const pct = Math.min(
    100,
    Math.max(8, Math.round((ms / maxStepDurationMs.value) * 100)),
  );
  return `${pct}%`;
}

const triggerSummary = computed(() =>
  formatTriggerLabel(props.trigger, t('workflows.triggers.MANUAL')),
);

const outputTone = computed(() => getExecutionStatusTone(props.run?.status));
</script>

<template>
  <div class="wf-graph">
    <div class="wf-graph__viewport">
      <div class="wf-graph__track">
        <!-- 触发器起始节点 -->
        <div class="wf-node wf-node--trigger">
          <div class="wf-node__top-bar wf-node__top-bar--trigger" />
          <div class="wf-node__body">
            <div class="wf-node__eyebrow">
              <span class="wf-node__kind">
                <Clock
                  v-if="trigger.type === 'INTERVAL'"
                  :size="12"
                  aria-hidden="true"
                />
                <CalendarClock
                  v-else-if="trigger.type === 'CRON'"
                  :size="12"
                  aria-hidden="true"
                />
                <Radio
                  v-else-if="trigger.type === 'EVENT'"
                  :size="12"
                  aria-hidden="true"
                />
                <Play v-else :size="12" aria-hidden="true" />
                <span>{{ t('workflows.pipeline.triggerNode') }}</span>
              </span>
              <span
                :class="[
                  'wf-node__state-pill',
                  enabled ? 'wf-node__state-pill--ok' : 'wf-node__state-pill--muted',
                ]"
              >
                {{ enabled ? t('workflows.enabledTag') : t('workflows.pausedTag') }}
              </span>
            </div>

            <div class="wf-node__title" :title="triggerSummary">
              {{ triggerSummary }}
            </div>

            <div class="wf-node__chips">
              <span class="wf-node__chip">{{ overlapPolicy }}</span>
              <span class="wf-node__chip">
                {{ t('workflows.dslStepsCount', {count: nodes.length}) }}
              </span>
            </div>
          </div>
        </div>

        <!-- 步骤节点链 -->
        <template v-for="node in nodes" :key="node.key">
          <div
            :class="['wf-edge', connectorClass(node)]"
            aria-hidden="true"
          >
            <span class="wf-edge__line" />
            <span class="wf-edge__arrow" />
          </div>

          <button
            type="button"
            :class="[
              'wf-node',
              'wf-node--step',
              nodeStatusClass(node),
              {'wf-node--selected': selectedStepKey === node.key},
            ]"
            @click="
              emit(
                'selectStep',
                selectedStepKey === node.key ? null : node.key,
              )
            "
          >
            <div class="wf-node__top-bar" />
            <div class="wf-node__body">
              <div class="wf-node__eyebrow">
                <span class="wf-node__step-index">
                  {{
                    node.isSingleRun
                      ? 'FN'
                      : String(node.index + 1).padStart(2, '0')
                  }}
                </span>
                <span class="wf-node__status-icon" aria-hidden="true">
                  <Loader2
                    v-if="node.trace?.status === 'RUNNING'"
                    :size="14"
                    class="wf-node__spin"
                  />
                  <CheckCircle2
                    v-else-if="node.trace?.status === 'SUCCEEDED'"
                    :size="14"
                  />
                  <AlertCircle
                    v-else-if="node.trace?.status === 'FAILED'"
                    :size="14"
                  />
                  <Slash
                    v-else-if="node.trace?.status === 'SKIPPED'"
                    :size="14"
                  />
                  <CircleDot v-else :size="13" />
                </span>
              </div>

              <div class="wf-node__title wf-node__title--mono" :title="node.name">
                {{ node.name }}
              </div>

              <div
                v-if="
                  node.hasRetry ||
                  node.hasWhen ||
                  node.hasTimeout ||
                  node.continueOnError
                "
                class="wf-node__chips"
              >
                <span v-if="node.hasWhen" class="wf-node__chip">when</span>
                <span v-if="node.hasRetry" class="wf-node__chip">retry</span>
                <span v-if="node.hasTimeout" class="wf-node__chip">timeout</span>
                <span v-if="node.continueOnError" class="wf-node__chip">
                  soft-fail
                </span>
              </div>
            </div>

            <div class="wf-node__footer">
              <span class="wf-node__footer-status">
                {{
                  node.trace
                    ? t(`workflows.steps.status.${node.trace.status}`)
                    : t('workflows.pipeline.readyState')
                }}
              </span>

              <span
                v-if="node.trace && node.trace.attempts > 1"
                class="wf-node__retry"
              >
                <RotateCw :size="10" aria-hidden="true" />
                {{ node.trace.attempts }}x
              </span>

              <span class="wf-node__duration">
                {{ formatDurationCompact(node.trace?.durationMs) }}
              </span>

              <span
                v-if="node.trace?.durationMs"
                class="wf-node__progress"
                :style="{width: durationBarWidth(node.trace.durationMs)}"
              />
            </div>
          </button>
        </template>

        <!-- 结束 / 输出汇总节点 -->
        <div
          :class="[
            'wf-edge',
            run?.status === 'SUCCEEDED'
              ? 'wf-edge--ok'
              : run?.status === 'FAILED' || run?.status === 'TIMEOUT'
                ? 'wf-edge--error'
                : run?.status === 'RUNNING'
                  ? 'wf-edge--running'
                  : 'wf-edge--idle',
          ]"
          aria-hidden="true"
        >
          <span class="wf-edge__line" />
          <span class="wf-edge__arrow" />
        </div>

        <div class="wf-node-end-col">
          <div :class="['wf-node', 'wf-node--output', `wf-node--end-${outputTone}`]">
            <div class="wf-node__top-bar" />
            <div class="wf-node__body">
              <div class="wf-node__eyebrow">
                <span class="wf-node__kind">
                  <Flag :size="12" aria-hidden="true" />
                  <span>{{ t('workflows.pipeline.outputNode') }}</span>
                </span>
              </div>

              <div class="wf-node__title">
                {{
                  run
                    ? t(`workflows.statusLabels.${run.status}`)
                    : t('workflows.pipeline.awaitingRun')
                }}
              </div>

              <div class="wf-node__chips">
                <span v-if="run" class="wf-node__chip wf-node__chip--mono">
                  {{ formatDurationCompact(run.durationMs) }}
                </span>
                <span v-if="run?.outputChanged" class="wf-node__chip wf-node__chip--accent">
                  {{ t('workflows.runMeta.changedYes') }}
                </span>
              </div>
            </div>
          </div>

          <div v-if="hasOnError" class="wf-onerror-pill">
            <ShieldAlert :size="12" aria-hidden="true" />
            <span>onError</span>
          </div>
        </div>
      </div>
    </div>

    <div class="wf-graph__legend">
      <span class="wf-graph__hint">
        {{ t('workflows.pipeline.clickNodeHint') }}
      </span>
      <button type="button" class="wf-graph__edit-link" @click="emit('openCode')">
        <Code2 :size="13" aria-hidden="true" />
        <span>{{ t('workflows.pipeline.editInCode') }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped>
.wf-graph {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background-color: var(--fl-bg-canvas);
  background-image: radial-gradient(var(--fl-grid-dot) 1.25px, transparent 1.25px);
  background-size: 18px 18px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.wf-graph__viewport {
  width: 100%;
  overflow-x: auto;
  padding: 24px 20px;
}

.wf-graph__track {
  display: flex;
  align-items: center;
  min-width: max-content;
  margin: 0 auto;
}

/* 节点卡片通用骨架 */
.wf-node {
  position: relative;
  width: 196px;
  border-radius: var(--fl-radius-md);
  border: 1.5px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-card);
  color: var(--fl-fg-primary);
  text-align: left;
  overflow: hidden;
  flex-shrink: 0;
  transition:
    border-color var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast),
    transform var(--fl-transition-fast);
}

.wf-node--trigger {
  width: 186px;
  border-color: var(--fl-border-default);
}

.wf-node--output {
  width: 168px;
}

.wf-node--step {
  cursor: pointer;
  padding: 0;
  display: flex;
  flex-direction: column;
}

.wf-node--step:hover {
  border-color: var(--fl-border-default);
  transform: translateY(-1px);
}

.wf-node--selected {
  border-color: var(--fl-accent) !important;
  box-shadow: var(--fl-focus-ring);
}

.wf-node__top-bar {
  height: 3px;
  width: 100%;
  background-color: var(--fl-border-default);
}

.wf-node__top-bar--trigger {
  background-color: var(--fl-accent);
}

.wf-node--succeeded .wf-node__top-bar,
.wf-node--end-ok .wf-node__top-bar {
  background-color: var(--fl-status-ok);
}

.wf-node--succeeded {
  border-color: var(--fl-status-ok-border);
}

.wf-node--running .wf-node__top-bar,
.wf-node--end-info .wf-node__top-bar {
  background-color: var(--fl-status-info);
}

.wf-node--running {
  border-color: var(--fl-status-info-border);
}

.wf-node--failed .wf-node__top-bar,
.wf-node--end-error .wf-node__top-bar {
  background-color: var(--fl-status-error);
}

.wf-node--failed {
  border-color: var(--fl-status-error-border);
}

.wf-node--skipped {
  opacity: 0.72;
}

.wf-node__body {
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.wf-node__eyebrow {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.wf-node__kind {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: var(--fl-fg-muted);
}

.wf-node__step-index {
  padding: 1px 5px;
  border-radius: var(--fl-radius-sm);
  background-color: var(--fl-bg-muted);
  font-family: var(--fl-font-mono);
  font-size: 10.5px;
  font-weight: 700;
  color: var(--fl-fg-secondary);
}

.wf-node__state-pill {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  font-size: 10px;
  font-weight: 600;
}

.wf-node__state-pill--ok {
  background-color: var(--fl-status-ok-bg);
  color: var(--fl-status-ok);
  border: 1px solid var(--fl-status-ok-border);
}

.wf-node__state-pill--muted {
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-muted);
}

.wf-node__status-icon {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
}

.wf-node--succeeded .wf-node__status-icon {
  color: var(--fl-status-ok);
}

.wf-node--running .wf-node__status-icon {
  color: var(--fl-status-info);
}

.wf-node--failed .wf-node__status-icon {
  color: var(--fl-status-error);
}

.wf-node__spin {
  animation: wf-graph-spin 1s linear infinite;
}

@keyframes wf-graph-spin {
  to {
    transform: rotate(360deg);
  }
}

.wf-node__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-node__title--mono {
  font-family: var(--fl-font-mono);
  font-size: 12.5px;
}

.wf-node__chips {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.wf-node__chip {
  padding: 1px 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.wf-node__chip--mono {
  font-variant-numeric: tabular-nums;
}

.wf-node__chip--accent {
  border-color: var(--fl-status-info-border);
  background-color: var(--fl-status-info-bg);
  color: var(--fl-status-info);
}

.wf-node__footer {
  position: relative;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-top: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-size: 11px;
}

.wf-node__footer-status {
  font-weight: 600;
  color: var(--fl-fg-secondary);
}

.wf-node--succeeded .wf-node__footer-status {
  color: var(--fl-status-ok);
}

.wf-node--running .wf-node__footer-status {
  color: var(--fl-status-info);
}

.wf-node--failed .wf-node__footer-status {
  color: var(--fl-status-error);
}

.wf-node__retry {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 0 4px;
  border-radius: var(--fl-radius-sm);
  background-color: var(--fl-status-warn-bg);
  border: 1px solid var(--fl-status-warn-border);
  color: var(--fl-status-warn);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  font-weight: 600;
}

.wf-node__duration {
  margin-left: auto;
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

.wf-node__progress {
  position: absolute;
  left: 0;
  bottom: 0;
  height: 2px;
  background-color: var(--fl-status-ok);
}

.wf-node--failed .wf-node__progress {
  background-color: var(--fl-status-error);
}

.wf-node--running .wf-node__progress {
  background-color: var(--fl-status-info);
}

/* 连接箭头 */
.wf-edge {
  width: 34px;
  display: flex;
  align-items: center;
  flex-shrink: 0;
  color: var(--fl-border-default);
}

.wf-edge--ok {
  color: var(--fl-status-ok);
}

.wf-edge--error {
  color: var(--fl-status-error);
}

.wf-edge--running {
  color: var(--fl-status-info);
}

.wf-edge__line {
  flex: 1 1 auto;
  height: 2px;
  background-color: currentColor;
}

.wf-edge--running .wf-edge__line {
  background: repeating-linear-gradient(
    90deg,
    currentColor 0 5px,
    transparent 5px 9px
  );
  animation: wf-edge-flow 0.6s linear infinite;
}

@keyframes wf-edge-flow {
  from {
    background-position: 0 0;
  }
  to {
    background-position: 9px 0;
  }
}

.wf-edge__arrow {
  width: 0;
  height: 0;
  border-top: 5px solid transparent;
  border-bottom: 5px solid transparent;
  border-left: 6px solid currentColor;
}

.wf-node-end-col {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
}

.wf-onerror-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-status-warn-border);
  background-color: var(--fl-status-warn-bg);
  color: var(--fl-status-warn);
  font-family: var(--fl-font-mono);
  font-size: 11px;
  font-weight: 600;
}

.wf-graph__legend {
  padding: 7px 14px;
  border-top: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  flex-wrap: wrap;
}

.wf-graph__hint {
  font-size: 11.5px;
  color: var(--fl-fg-muted);
}

.wf-graph__edit-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 600;
  color: var(--fl-accent);
  cursor: pointer;
}

.wf-graph__edit-link:hover {
  color: var(--fl-accent-hover);
  text-decoration: underline;
}
</style>
