<script setup lang="ts">
/**
 * 工作流步骤执行时间线组件：
 * 展示每个步骤的状态、重试次数、耗时占比条，并支持展开查看截断后的步骤输出与错误信息。
 */

import {
  AlertCircle,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Copy,
  Loader2,
  MinusCircle,
  RotateCw,
  Slash,
} from '@lucide/vue';
import {computed, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import type {StepTrace} from '@/api/workflow/types';

const props = defineProps<{
  steps: StepTrace[];
  totalDurationMs?: number | null;
}>();

const {t} = useI18n();

const expandedKeys = ref<Record<string, boolean>>({});
const copiedKey = ref<string | null>(null);

const baseDurationMs = computed(() => {
  const fromRun = props.totalDurationMs ?? 0;
  const fromSum = props.steps.reduce((acc, s) => acc + (s.durationMs ?? 0), 0);
  return Math.max(fromRun, fromSum, 1);
});

function stepKey(step: StepTrace): string {
  return `${step.index}:${step.name}`;
}

function isExpanded(step: StepTrace): boolean {
  const key = stepKey(step);
  if (key in expandedKeys.value) {
    return Boolean(expandedKeys.value[key]);
  }
  return step.status === 'FAILED';
}

function toggleStep(step: StepTrace): void {
  const key = stepKey(step);
  expandedKeys.value = {
    ...expandedKeys.value,
    [key]: !isExpanded(step),
  };
}

function formatDuration(ms?: number | null): string {
  if (ms === null || ms === undefined) {
    return '—';
  }
  if (ms < 1000) {
    return `${ms} ms`;
  }
  return `${(ms / 1000).toFixed(2)} s`;
}

function durationPercent(ms?: number | null): number {
  if (!ms || ms <= 0) {
    return 0;
  }
  return Math.min(100, Math.max(4, Math.round((ms / baseDurationMs.value) * 100)));
}

function formatOutputPreview(raw?: string | null): string {
  if (!raw) {
    return '';
  }
  try {
    return JSON.stringify(JSON.parse(raw), null, 2);
  } catch {
    return raw;
  }
}

async function copyText(key: string, text: string): Promise<void> {
  try {
    await navigator.clipboard.writeText(text);
    copiedKey.value = key;
    window.setTimeout(() => {
      if (copiedKey.value === key) {
        copiedKey.value = null;
      }
    }, 1500);
  } catch {
    // 忽略无剪贴板权限时的错误
  }
}
</script>

<template>
  <div class="wf-timeline">
    <div class="wf-timeline__header">
      <span class="wf-timeline__title">
        {{ t('workflows.steps.title', {count: steps.length}) }}
      </span>
    </div>

    <ol class="wf-timeline__list">
      <li
        v-for="step in steps"
        :key="stepKey(step)"
        :class="['wf-step', `wf-step--${step.status.toLowerCase()}`]"
      >
        <button
          type="button"
          class="wf-step__row"
          :aria-expanded="isExpanded(step)"
          @click="toggleStep(step)"
        >
          <span class="wf-step__caret" aria-hidden="true">
            <ChevronDown v-if="isExpanded(step)" :size="13" />
            <ChevronRight v-else :size="13" />
          </span>

          <span class="wf-step__index">{{ step.index + 1 }}</span>

          <span class="wf-step__icon" aria-hidden="true">
            <Loader2
              v-if="step.status === 'RUNNING'"
              :size="13"
              class="wf-step__spin"
            />
            <CheckCircle2 v-else-if="step.status === 'SUCCEEDED'" :size="13" />
            <AlertCircle v-else-if="step.status === 'FAILED'" :size="13" />
            <Slash v-else-if="step.status === 'SKIPPED'" :size="13" />
            <MinusCircle v-else :size="13" />
          </span>

          <span class="wf-step__name">{{ step.name }}</span>

          <span class="wf-step__status">
            {{ t(`workflows.steps.status.${step.status}`) }}
          </span>

          <span v-if="step.attempts > 1" class="wf-step__retry">
            <RotateCw :size="11" aria-hidden="true" />
            {{ t('workflows.steps.retried', {count: step.attempts - 1}) }}
          </span>

          <span class="wf-step__bar-wrap" aria-hidden="true">
            <span
              class="wf-step__bar"
              :style="{width: `${durationPercent(step.durationMs)}%`}"
            />
          </span>

          <span class="wf-step__duration">
            {{ formatDuration(step.durationMs) }}
          </span>
        </button>

        <div v-if="isExpanded(step)" class="wf-step__detail">
          <div v-if="step.errorMessage" class="wf-step__error">
            <div class="wf-step__detail-head">
              <span>{{ t('workflows.steps.errorLabel') }}</span>
            </div>
            <pre>{{ step.errorMessage }}</pre>
          </div>

          <div v-if="step.output" class="wf-step__output">
            <div class="wf-step__detail-head">
              <span>{{ t('workflows.steps.outputLabel') }}</span>
              <button
                type="button"
                class="wf-step__copy"
                @click.stop="copyText(stepKey(step), formatOutputPreview(step.output))"
              >
                <Check v-if="copiedKey === stepKey(step)" :size="12" />
                <Copy v-else :size="12" />
                <span>{{
                  copiedKey === stepKey(step)
                    ? t('workflows.steps.copied')
                    : t('workflows.steps.copy')
                }}</span>
              </button>
            </div>
            <pre>{{ formatOutputPreview(step.output) }}</pre>
          </div>

          <p
            v-if="!step.errorMessage && !step.output"
            class="wf-step__empty"
          >
            {{
              step.status === 'SKIPPED'
                ? t('workflows.steps.skippedHint')
                : t('workflows.steps.noOutput')
            }}
          </p>
        </div>
      </li>
    </ol>
  </div>
</template>

<style scoped>
.wf-timeline {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-md);
  background-color: var(--fl-bg-surface);
  margin-bottom: var(--fl-space-3);
  overflow: hidden;
}

.wf-timeline__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 10px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.wf-timeline__title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.01em;
  color: var(--fl-fg-secondary);
}

.wf-timeline__list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.wf-step + .wf-step {
  border-top: 1px solid var(--fl-border-subtle);
}

.wf-step__row {
  width: 100%;
  display: grid;
  grid-template-columns: 14px 18px 15px minmax(90px, auto) auto auto minmax(48px, 1fr) 64px;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
  transition: background-color var(--fl-transition-fast);
}

.wf-step__row:hover {
  background-color: var(--fl-bg-hover);
}

.wf-step__caret {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
}

.wf-step__index {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.wf-step__icon {
  display: inline-flex;
  align-items: center;
  color: var(--fl-status-neutral);
}

.wf-step--succeeded .wf-step__icon {
  color: var(--fl-status-ok);
}

.wf-step--running .wf-step__icon,
.wf-step--running .wf-step__status {
  color: var(--fl-status-info);
}

.wf-step--failed .wf-step__icon,
.wf-step--failed .wf-step__status {
  color: var(--fl-status-error);
}

.wf-step--skipped .wf-step__name,
.wf-step--skipped .wf-step__status,
.wf-step--cancelled .wf-step__status {
  color: var(--fl-fg-muted);
}

.wf-step__spin {
  animation: wf-step-spin 1s linear infinite;
}

@keyframes wf-step-spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

.wf-step__name {
  font-family: var(--fl-font-mono);
  font-size: 12px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-step__status {
  font-size: 11px;
  color: var(--fl-fg-secondary);
  white-space: nowrap;
}

.wf-step--succeeded .wf-step__status {
  color: var(--fl-status-ok);
}

.wf-step__retry {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 10.5px;
  color: var(--fl-status-warn);
  padding: 1px 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-status-warn-border);
  background-color: var(--fl-status-warn-bg);
  white-space: nowrap;
}

.wf-step__bar-wrap {
  height: 3px;
  border-radius: 2px;
  background-color: var(--fl-bg-muted);
  overflow: hidden;
}

.wf-step__bar {
  display: block;
  height: 100%;
  border-radius: 2px;
  background-color: var(--fl-fg-muted);
  transition: width 180ms ease;
}

.wf-step--succeeded .wf-step__bar {
  background-color: var(--fl-status-ok);
}

.wf-step--running .wf-step__bar {
  background-color: var(--fl-status-info);
}

.wf-step--failed .wf-step__bar {
  background-color: var(--fl-status-error);
}

.wf-step__duration {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-secondary);
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.wf-step__detail {
  padding: 8px 12px 10px 44px;
  border-top: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-canvas);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.wf-step__detail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--fl-fg-muted);
  margin-bottom: 4px;
}

.wf-step__copy {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  font-size: 11px;
  cursor: pointer;
}

.wf-step__copy:hover {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.wf-step__output pre,
.wf-step__error pre {
  margin: 0;
  padding: 8px 10px;
  border-radius: var(--fl-radius-sm);
  font-family: var(--fl-font-mono);
  font-size: 11.5px;
  line-height: 1.45;
  max-height: 180px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
}

.wf-step__output pre {
  background-color: var(--fl-bg-surface);
  border: 1px solid var(--fl-border-subtle);
  color: var(--fl-fg-primary);
}

.wf-step__error pre {
  background-color: var(--fl-alert-error-bg);
  border: 1px solid var(--fl-alert-error-border);
  color: var(--fl-alert-error-fg);
}

.wf-step__empty {
  margin: 0;
  font-size: 11.5px;
  color: var(--fl-fg-muted);
}
</style>
