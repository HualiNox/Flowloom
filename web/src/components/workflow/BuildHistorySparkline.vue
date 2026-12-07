<script setup lang="ts">
/**
 * Buildkite 风格流水线近期构建历史柱状条（Sparkline）：
 * 最多展示最近 25 次构建，柱高按耗时比例归一、颜色按状态映射，
 * 悬停展示单次构建摘要，点击柱条直达该次构建详情。
 */

import {computed} from 'vue';
import {useI18n} from 'vue-i18n';
import type {ExecutionStatus, RecentRunSummary} from '@/api/workflow/types';
import {
  formatDurationCompact,
  formatRunTimestamp,
} from '@/utils/workflowTemplates';

interface Props {
  runs: RecentRunSummary[];
  maxBars?: number;
}

const props = withDefaults(defineProps<Props>(), {
  maxBars: 25,
});

const emit = defineEmits<{
  selectRun: [runId: string];
}>();

const {t} = useI18n();

interface SparkSlot {
  key: string;
  run: RecentRunSummary | null;
  heightPct: number;
  tone: 'ok' | 'error' | 'info' | 'neutral' | 'empty';
  tooltip: string;
}

function statusToTone(
  status: ExecutionStatus,
): 'ok' | 'error' | 'info' | 'neutral' {
  switch (status) {
    case 'SUCCEEDED':
      return 'ok';
    case 'FAILED':
    case 'TIMEOUT':
      return 'error';
    case 'RUNNING':
    case 'PENDING':
      return 'info';
    default:
      return 'neutral';
  }
}

const slots = computed<SparkSlot[]>(() => {
  const windowed = props.runs.slice(-props.maxBars);
  const maxDur = windowed.reduce((acc, item) => {
    const dur = item.durationMs ?? 0;
    return dur > acc ? dur : acc;
  }, 0);

  const emptyCount = Math.max(0, props.maxBars - windowed.length);
  const result: SparkSlot[] = [];

  for (let i = 0; i < emptyCount; i += 1) {
    result.push({
      key: `empty-${i}`,
      run: null,
      heightPct: 16,
      tone: 'empty',
      tooltip: '',
    });
  }

  for (const run of windowed) {
    const dur = run.durationMs ?? 0;
    let heightPct = 42;
    if (run.status === 'RUNNING' || run.status === 'PENDING') {
      heightPct = 68;
    } else if (maxDur > 0) {
      heightPct = Math.round(24 + (dur / maxDur) * 76);
    }
    const statusLabel = t(`workflows.statusLabels.${run.status}`);
    const durText = formatDurationCompact(run.durationMs);
    const tsText = formatRunTimestamp(run.startedAt);
    result.push({
      key: run.runId,
      run,
      heightPct: Math.min(100, Math.max(22, heightPct)),
      tone: statusToTone(run.status),
      tooltip: `#${run.runNumber || '?'} · ${statusLabel} · ${durText} · ${tsText}`,
    });
  }

  return result;
});

function handleBarClick(event: MouseEvent, slot: SparkSlot): void {
  if (!slot.run) {
    return;
  }
  event.stopPropagation();
  emit('selectRun', slot.run.runId);
}
</script>

<template>
  <div
    class="bk-sparkline"
    role="group"
    :aria-label="t('workflows.buildkite.sparklineAria')"
  >
    <button
      v-for="slot in slots"
      :key="slot.key"
      type="button"
      class="bk-sparkline__slot"
      :class="{
        'bk-sparkline__slot--interactive': slot.run !== null,
      }"
      :disabled="slot.run === null"
      :title="slot.tooltip || undefined"
      @click="handleBarClick($event, slot)"
    >
      <span
        class="bk-sparkline__bar"
        :class="`bk-sparkline__bar--${slot.tone}`"
        :style="{height: `${slot.heightPct}%`}"
      />
    </button>
  </div>
</template>

<style scoped>
.bk-sparkline {
  display: inline-flex;
  align-items: flex-end;
  gap: 2px;
  height: 1.75rem;
  padding: 2px 0;
}

.bk-sparkline__slot {
  display: inline-flex;
  align-items: flex-end;
  justify-content: center;
  width: 5px;
  height: 100%;
  padding: 0;
  border: none;
  background: transparent;
  cursor: default;
}

.bk-sparkline__slot--interactive {
  cursor: pointer;
}

.bk-sparkline__slot--interactive:hover .bk-sparkline__bar {
  filter: brightness(1.18);
  transform: scaleY(1.06);
}

.bk-sparkline__bar {
  display: block;
  width: 4px;
  border-radius: 1.5px;
  transform-origin: bottom center;
  transition:
    transform var(--fl-transition-fast),
    filter var(--fl-transition-fast),
    height var(--fl-transition-base);
}

.bk-sparkline__bar--ok {
  background: var(--fl-status-ok);
}

.bk-sparkline__bar--error {
  background: var(--fl-status-error);
}

.bk-sparkline__bar--info {
  background: var(--fl-status-info);
  animation: bk-spark-pulse 1.6s ease-in-out infinite;
}

.bk-sparkline__bar--neutral {
  background: var(--fl-status-neutral);
}

.bk-sparkline__bar--empty {
  background: var(--fl-border-subtle);
  opacity: 0.65;
}

@keyframes bk-spark-pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.45;
  }
}
</style>
