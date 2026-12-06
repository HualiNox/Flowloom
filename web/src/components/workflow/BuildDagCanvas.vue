<script setup lang="ts">
/**
 * Buildkite 风格多泳道步骤编排 DAG 画布组件（BuildDagCanvas）：
 * - 当流水线未声明 `dependsOn` 时，按从左到右线性步骤链路排布；
 * - 当声明了 `dependsOn` 时，自动计算拓扑层级列（Columns）并在每列内纵向堆叠并行泳道（Lanes），
 *   通过动态测量的 SVG 贝塞尔连线连接上下游步骤，并在悬停或激活步骤时高亮关联依赖边；
 * - 点击任意步骤胶囊自动展开并滚动定位至下方对应的步骤日志面板。
 */

import {
  CheckCircle2,
  Clock,
  GitFork,
  Loader2,
  Slash,
  XCircle,
} from '@lucide/vue';
import {computed, nextTick, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {StepStatus} from '@/api/workflow/types';
import {formatDurationCompact} from '@/utils/workflowTemplates';

export interface DagCanvasNode {
  key: string;
  stepIndex: number | null;
  title: string;
  status?: StepStatus | null;
  durationMs?: number | null;
  dependsOn: string[];
  expanded: boolean;
}

interface DagEdgeSegment {
  id: string;
  fromKey: string;
  toKey: string;
  d: string;
  active: boolean;
  tone: 'ok' | 'error' | 'info' | 'neutral';
}

interface Props {
  nodes: DagCanvasNode[];
}

const props = defineProps<Props>();

const emit = defineEmits<{
  select: [key: string];
  expandAll: [];
  collapseAll: [];
}>();

const {t} = useI18n();

const stageRef = ref<HTMLDivElement | null>(null);
const nodeRefs = new Map<string, HTMLButtonElement>();
const hoveredKey = ref<string | null>(null);
const svgSize = ref<{width: number; height: number}>({width: 0, height: 0});
const edges = ref<DagEdgeSegment[]>([]);

let resizeObserver: ResizeObserver | null = null;
let rafId: number | null = null;

const hasExplicitDag = computed<boolean>(() =>
  props.nodes.some((n) => n.dependsOn.length > 0),
);

const columns = computed<DagCanvasNode[][]>(() => {
  const list = props.nodes;
  if (list.length === 0) {
    return [];
  }

  if (!hasExplicitDag.value) {
    return list.map((node) => [node]);
  }

  const byTitle = new Map<string, DagCanvasNode>();
  for (const node of list) {
    if (!byTitle.has(node.title)) {
      byTitle.set(node.title, node);
    }
  }

  const levelCache = new Map<string, number>();
  const visiting = new Set<string>();

  const computeLevel = (node: DagCanvasNode): number => {
    const cached = levelCache.get(node.key);
    if (cached !== undefined) {
      return cached;
    }
    if (visiting.has(node.key) || node.dependsOn.length === 0) {
      levelCache.set(node.key, 0);
      return 0;
    }
    visiting.add(node.key);
    let maxParentLevel = -1;
    for (const depName of node.dependsOn) {
      const parent = byTitle.get(depName);
      if (parent && parent.key !== node.key) {
        maxParentLevel = Math.max(maxParentLevel, computeLevel(parent));
      }
    }
    visiting.delete(node.key);
    const lvl = maxParentLevel + 1;
    levelCache.set(node.key, lvl);
    return lvl;
  };

  let maxLevel = 0;
  for (const node of list) {
    maxLevel = Math.max(maxLevel, computeLevel(node));
  }

  const cols: DagCanvasNode[][] = Array.from(
    {length: maxLevel + 1},
    () => [],
  );
  for (const node of list) {
    const lvl = levelCache.get(node.key) ?? 0;
    cols[lvl]!.push(node);
  }
  return cols.filter((c) => c.length > 0);
});

const maxParallelLanes = computed<number>(() => {
  let max = 1;
  for (const col of columns.value) {
    if (col.length > max) {
      max = col.length;
    }
  }
  return max;
});

function setNodeRef(key: string, el: unknown): void {
  if (el instanceof HTMLButtonElement) {
    nodeRefs.set(key, el);
  } else {
    nodeRefs.delete(key);
  }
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

function measureEdges(): void {
  const stage = stageRef.value;
  if (!stage) {
    edges.value = [];
    return;
  }

  const stageRect = stage.getBoundingClientRect();
  svgSize.value = {
    width: Math.max(stage.scrollWidth, Math.round(stageRect.width)),
    height: Math.max(stage.scrollHeight, Math.round(stageRect.height)),
  };

  const list = props.nodes;
  if (list.length <= 1) {
    edges.value = [];
    return;
  }

  const pairs: Array<{from: DagCanvasNode; to: DagCanvasNode}> = [];
  if (hasExplicitDag.value) {
    const byTitle = new Map<string, DagCanvasNode>();
    for (const node of list) {
      if (!byTitle.has(node.title)) {
        byTitle.set(node.title, node);
      }
    }
    for (const node of list) {
      for (const depName of node.dependsOn) {
        const parent = byTitle.get(depName);
        if (parent && parent.key !== node.key) {
          pairs.push({from: parent, to: node});
        }
      }
    }
  } else {
    for (let i = 1; i < list.length; i += 1) {
      pairs.push({from: list[i - 1]!, to: list[i]!});
    }
  }

  const scrollLeft = stage.scrollLeft;
  const scrollTop = stage.scrollTop;
  const focusKey = hoveredKey.value;
  const segments: DagEdgeSegment[] = [];

  for (const {from, to} of pairs) {
    const fromEl = nodeRefs.get(from.key);
    const toEl = nodeRefs.get(to.key);
    if (!fromEl || !toEl) {
      continue;
    }
    const r1 = fromEl.getBoundingClientRect();
    const r2 = toEl.getBoundingClientRect();

    const x1 = r1.right - stageRect.left + scrollLeft;
    const y1 = r1.top - stageRect.top + scrollTop + r1.height / 2;
    const x2 = r2.left - stageRect.left + scrollLeft;
    const y2 = r2.top - stageRect.top + scrollTop + r2.height / 2;

    const dx = Math.max(20, Math.abs(x2 - x1) * 0.5);
    const d = `M ${x1.toFixed(1)} ${y1.toFixed(1)} C ${(x1 + dx).toFixed(1)} ${y1.toFixed(1)}, ${(x2 - dx).toFixed(1)} ${y2.toFixed(1)}, ${x2.toFixed(1)} ${y2.toFixed(1)}`;
    const active =
      (focusKey !== null &&
        (focusKey === from.key || focusKey === to.key)) ||
      from.expanded ||
      to.expanded;

    segments.push({
      id: `${from.key}->${to.key}`,
      fromKey: from.key,
      toKey: to.key,
      d,
      active,
      tone: stepPillTone(from.status),
    });
  }

  edges.value = segments;
}

function scheduleMeasure(): void {
  if (rafId !== null) {
    cancelAnimationFrame(rafId);
  }
  rafId = requestAnimationFrame(() => {
    rafId = null;
    measureEdges();
  });
}

watch(
  () => [props.nodes, hoveredKey.value],
  async () => {
    await nextTick();
    scheduleMeasure();
  },
  {deep: true},
);

onMounted(() => {
  void nextTick().then(measureEdges);
  if (typeof ResizeObserver !== 'undefined' && stageRef.value) {
    resizeObserver = new ResizeObserver(() => {
      scheduleMeasure();
    });
    resizeObserver.observe(stageRef.value);
  }
});

onUnmounted(() => {
  if (rafId !== null) {
    cancelAnimationFrame(rafId);
    rafId = null;
  }
  resizeObserver?.disconnect();
  resizeObserver = null;
});
</script>

<template>
  <section
    class="bk-step-canvas"
    :aria-label="t('workflows.buildkite.stepCanvasAria')"
  >
    <div ref="stageRef" class="bk-dag-stage">
      <svg
        v-if="edges.length > 0 && svgSize.width > 0"
        class="bk-dag-svg"
        :width="svgSize.width"
        :height="svgSize.height"
        :viewBox="`0 0 ${svgSize.width} ${svgSize.height}`"
        aria-hidden="true"
      >
        <path
          v-for="edge in edges"
          :key="edge.id"
          :d="edge.d"
          class="bk-dag-edge"
          :class="[
            `bk-dag-edge--${edge.tone}`,
            {'bk-dag-edge--active': edge.active},
          ]"
        />
      </svg>

      <div class="bk-dag-columns">
        <div
          v-for="(col, colIdx) in columns"
          :key="colIdx"
          class="bk-dag-col"
        >
          <button
            v-for="node in col"
            :key="node.key"
            :ref="(el) => setNodeRef(node.key, el)"
            type="button"
            class="bk-step-pill"
            :class="[
              `bk-step-pill--${stepPillTone(node.status)}`,
              {'bk-step-pill--active': node.expanded},
            ]"
            @mouseenter="hoveredKey = node.key"
            @mouseleave="hoveredKey = null"
            @click="emit('select', node.key)"
          >
            <Loader2
              v-if="node.status === 'RUNNING'"
              :size="13"
              class="bk-spin"
              aria-hidden="true"
            />
            <CheckCircle2
              v-else-if="node.status === 'SUCCEEDED'"
              :size="13"
              aria-hidden="true"
            />
            <XCircle
              v-else-if="node.status === 'FAILED'"
              :size="13"
              aria-hidden="true"
            />
            <Slash
              v-else-if="node.status === 'SKIPPED'"
              :size="12"
              aria-hidden="true"
            />
            <Clock v-else :size="12" aria-hidden="true" />

            <span class="bk-step-pill__name">{{ node.title }}</span>
            <span
              v-if="node.durationMs !== null && node.durationMs !== undefined"
              class="bk-step-pill__dur"
            >
              {{ formatDurationCompact(node.durationMs) }}
            </span>
          </button>
        </div>
      </div>
    </div>

    <div class="bk-step-canvas__right">
      <span v-if="hasExplicitDag" class="bk-dag-badge">
        <GitFork :size="11" aria-hidden="true" />
        <span>
          {{
            maxParallelLanes > 1
              ? t('workflows.buildkite.dagParallelBadge', {lanes: maxParallelLanes})
              : t('workflows.buildkite.dagBadge')
          }}
        </span>
      </span>

      <div class="bk-step-canvas__controls">
        <button type="button" class="bk-link-btn" @click="emit('expandAll')">
          {{ t('workflows.buildkite.expandAll') }}
        </button>
        <span class="bk-sep">·</span>
        <button type="button" class="bk-link-btn" @click="emit('collapseAll')">
          {{ t('workflows.buildkite.collapseAll') }}
        </button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.bk-step-canvas {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  padding: 10px 14px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  overflow-x: auto;
}

.bk-dag-stage {
  position: relative;
  display: flex;
  align-items: center;
  min-width: 0;
  padding: 2px 0;
}

.bk-dag-svg {
  position: absolute;
  inset: 0;
  pointer-events: none;
  overflow: visible;
}

.bk-dag-edge {
  fill: none;
  stroke: var(--fl-border-strong);
  stroke-width: 1.5;
  opacity: 0.72;
  transition:
    stroke var(--fl-transition-fast),
    stroke-width var(--fl-transition-fast),
    opacity var(--fl-transition-fast);
}

.bk-dag-edge--ok {
  stroke: color-mix(in srgb, var(--fl-status-ok) 58%, var(--fl-border-strong));
}

.bk-dag-edge--error {
  stroke: color-mix(in srgb, var(--fl-status-error) 62%, var(--fl-border-strong));
}

.bk-dag-edge--info {
  stroke: color-mix(in srgb, var(--fl-status-info) 65%, var(--fl-border-strong));
}

.bk-dag-edge--active {
  stroke-width: 2.1;
  opacity: 1;
}

.bk-dag-columns {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 28px;
}

.bk-dag-col {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 8px;
}

.bk-step-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-size: 12px;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast);
}

.bk-step-pill:hover {
  background: var(--fl-bg-subtle);
  border-color: var(--fl-border-strong);
}

.bk-step-pill--ok {
  color: var(--fl-status-ok);
  border-color: color-mix(in srgb, var(--fl-status-ok) 35%, var(--fl-border-subtle));
  background: color-mix(in srgb, var(--fl-status-ok) 5%, var(--fl-bg-surface));
}

.bk-step-pill--error {
  color: var(--fl-status-error);
  border-color: color-mix(in srgb, var(--fl-status-error) 38%, var(--fl-border-subtle));
  background: color-mix(in srgb, var(--fl-status-error) 6%, var(--fl-bg-surface));
}

.bk-step-pill--info {
  color: var(--fl-status-info);
  border-color: color-mix(in srgb, var(--fl-status-info) 42%, var(--fl-border-subtle));
  background: color-mix(in srgb, var(--fl-status-info) 7%, var(--fl-bg-surface));
}

.bk-step-pill--active {
  box-shadow: 0 0 0 2px var(--fl-accent-subtle);
  border-color: var(--fl-accent-fg);
}

.bk-step-pill__name {
  color: var(--fl-fg-primary);
}

.bk-step-pill__dur {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-step-canvas__right {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.bk-dag-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border-radius: 999px;
  border: 1px solid color-mix(in srgb, var(--fl-accent-fg) 26%, var(--fl-border-subtle));
  background: var(--fl-accent-subtle);
  color: var(--fl-accent-fg);
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}

.bk-step-canvas__controls {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.bk-link-btn {
  border: none;
  background: transparent;
  padding: 2px 4px;
  font-size: 12px;
  color: var(--fl-fg-muted);
  cursor: pointer;
}

.bk-link-btn:hover {
  color: var(--fl-fg-primary);
}

.bk-sep {
  color: var(--fl-fg-muted);
}

.bk-spin {
  animation: bk-spin 1s linear infinite;
}

@keyframes bk-spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}
</style>
