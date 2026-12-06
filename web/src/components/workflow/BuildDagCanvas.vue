<script setup lang="ts">
/**
 * Buildkite 风格流水线拓扑流程图画布组件（BuildDagCanvas）：
 * - 同时服务「构建详情页运行态（variant="build"）」与「脚本编辑器静态编排预览（variant="editor"）」；
 * - 支持「流程图画布（canvas）」与「紧凑步骤条（strip）」双视图切换：
 *   - canvas 模式提供点阵网格底板、正交圆角地铁线连线、跨列避让绕行、缩放与拖拽平移；
 *   - 悬停节点自动递归高亮完整的上游祖先与下游后继链路；
 *   - 节点卡片展示状态色条/图标、耗时/源码行号、重试次数、when 守卫、timeout 与软失败（continueOnError）徽标。
 */

import {
  AlertTriangle,
  CheckCircle2,
  Clock,
  GitFork,
  LayoutGrid,
  Loader2,
  Maximize2,
  Minus,
  Plus,
  RotateCcw,
  Rows3,
  Slash,
  Terminal,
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
  expanded?: boolean;
  attempts?: number;
  hasRetry?: boolean;
  hasWhen?: boolean;
  hasTimeout?: boolean;
  continueOnError?: boolean;
  sourceLine?: number | null;
  active?: boolean;
}

interface DagEdgeSegment {
  id: string;
  fromKey: string;
  toKey: string;
  d: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  active: boolean;
  dimmed: boolean;
  tone: 'ok' | 'error' | 'warn' | 'info' | 'neutral';
}

interface Props {
  nodes: DagCanvasNode[];
  variant?: 'build' | 'editor';
  defaultMode?: 'strip' | 'canvas';
  allowModeSwitch?: boolean;
  showAccordionControls?: boolean;
}

const props = withDefaults(defineProps<Props>(), {
  variant: 'build',
  defaultMode: 'canvas',
  allowModeSwitch: true,
  showAccordionControls: undefined,
});

const emit = defineEmits<{
  select: [key: string];
  expandAll: [];
  collapseAll: [];
}>();

const {t} = useI18n();

const viewMode = ref<'strip' | 'canvas'>(props.defaultMode);
const zoom = ref<number>(1);
const panX = ref<number>(0);
const panY = ref<number>(0);
const isPanning = ref<boolean>(false);

const viewportRef = ref<HTMLDivElement | null>(null);
const worldRef = ref<HTMLDivElement | null>(null);
const nodeRefs = new Map<string, HTMLButtonElement>();
const hoveredKey = ref<string | null>(null);
const svgSize = ref<{width: number; height: number}>({width: 0, height: 0});
const edges = ref<DagEdgeSegment[]>([]);

let resizeObserver: ResizeObserver | null = null;
let rafId: number | null = null;
let panStartClientX = 0;
let panStartClientY = 0;
let panOriginX = 0;
let panOriginY = 0;

const showExpandCollapse = computed<boolean>(() =>
  props.showAccordionControls !== undefined
    ? props.showAccordionControls
    : props.variant === 'build',
);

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

const edgePairs = computed<Array<{from: DagCanvasNode; to: DagCanvasNode}>>(() => {
  const list = props.nodes;
  if (list.length <= 1) {
    return [];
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
  return pairs;
});

const incomingKeys = computed<Set<string>>(() => {
  const set = new Set<string>();
  for (const p of edgePairs.value) {
    set.add(p.to.key);
  }
  return set;
});

const outgoingKeys = computed<Set<string>>(() => {
  const set = new Set<string>();
  for (const p of edgePairs.value) {
    set.add(p.from.key);
  }
  return set;
});

/** 悬停节点时递归计算完整上下游血缘（祖先 + 后继） */
const hoverLineage = computed<{nodes: Set<string>; edges: Set<string>} | null>(
  () => {
    const focus = hoveredKey.value;
    if (!focus) {
      return null;
    }

    const parentsMap = new Map<string, string[]>();
    const childrenMap = new Map<string, string[]>();
    for (const {from, to} of edgePairs.value) {
      let cs = childrenMap.get(from.key);
      if (!cs) {
        cs = [];
        childrenMap.set(from.key, cs);
      }
      cs.push(to.key);

      let ps = parentsMap.get(to.key);
      if (!ps) {
        ps = [];
        parentsMap.set(to.key, ps);
      }
      ps.push(from.key);
    }

    const activeNodes = new Set<string>([focus]);
    const activeEdges = new Set<string>();

    // BFS 上游祖先
    const upQueue = [focus];
    const upSeen = new Set<string>([focus]);
    while (upQueue.length > 0) {
      const cur = upQueue.shift()!;
      for (const p of parentsMap.get(cur) ?? []) {
        activeEdges.add(`${p}->${cur}`);
        activeNodes.add(p);
        if (!upSeen.has(p)) {
          upSeen.add(p);
          upQueue.push(p);
        }
      }
    }

    // BFS 下游后继
    const downQueue = [focus];
    const downSeen = new Set<string>([focus]);
    while (downQueue.length > 0) {
      const cur = downQueue.shift()!;
      for (const c of childrenMap.get(cur) ?? []) {
        activeEdges.add(`${cur}->${c}`);
        activeNodes.add(c);
        if (!downSeen.has(c)) {
          downSeen.add(c);
          downQueue.push(c);
        }
      }
    }

    return {nodes: activeNodes, edges: activeEdges};
  },
);

const zoomPercent = computed<number>(() => Math.round(zoom.value * 100));

function setNodeRef(key: string, el: unknown): void {
  if (el instanceof HTMLButtonElement) {
    nodeRefs.set(key, el);
  } else {
    nodeRefs.delete(key);
  }
}

function nodeTone(
  node: DagCanvasNode,
): 'ok' | 'error' | 'warn' | 'info' | 'neutral' {
  if (node.status === 'FAILED' && node.continueOnError) {
    return 'warn';
  }
  switch (node.status) {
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

function stepMetaChips(node: DagCanvasNode): Array<{label: string; tone?: string}> {
  const chips: Array<{label: string; tone?: string}> = [];
  if (node.attempts && node.attempts > 1) {
    chips.push({label: `×${node.attempts}`, tone: 'warn'});
  } else if (node.hasRetry) {
    chips.push({label: 'retry'});
  }
  if (node.hasWhen) {
    chips.push({label: 'when'});
  }
  if (node.hasTimeout) {
    chips.push({label: 'timeout'});
  }
  if (node.continueOnError) {
    chips.push({label: 'soft-fail', tone: 'warn'});
  }
  return chips;
}

/** 生成 Buildkite 风格正交圆角地铁连线 */
function buildOrthogonalPath(
  x1: number,
  y1: number,
  x2: number,
  y2: number,
  bypassY: number | null,
): string {
  if (bypassY !== null) {
    const cx1 = x1 + 20;
    const cx2 = x2 - 20;
    const dir1 = bypassY > y1 ? 1 : -1;
    const dir2 = y2 > bypassY ? 1 : -1;
    const r1 = Math.min(8, Math.abs(bypassY - y1) / 2, Math.abs(cx1 - x1) / 2);
    const r2 = Math.min(8, Math.abs(y2 - bypassY) / 2, Math.abs(x2 - cx2) / 2);
    const rMid1 = Math.min(8, Math.abs(bypassY - y1) / 2, Math.abs(cx2 - cx1) / 2);
    const rMid2 = Math.min(8, Math.abs(y2 - bypassY) / 2, Math.abs(cx2 - cx1) / 2);

    return [
      `M ${x1.toFixed(1)} ${y1.toFixed(1)}`,
      `L ${(cx1 - r1).toFixed(1)} ${y1.toFixed(1)}`,
      `Q ${cx1.toFixed(1)} ${y1.toFixed(1)} ${cx1.toFixed(1)} ${(y1 + dir1 * r1).toFixed(1)}`,
      `L ${cx1.toFixed(1)} ${(bypassY - dir1 * rMid1).toFixed(1)}`,
      `Q ${cx1.toFixed(1)} ${bypassY.toFixed(1)} ${(cx1 + rMid1).toFixed(1)} ${bypassY.toFixed(1)}`,
      `L ${(cx2 - rMid2).toFixed(1)} ${bypassY.toFixed(1)}`,
      `Q ${cx2.toFixed(1)} ${bypassY.toFixed(1)} ${cx2.toFixed(1)} ${(bypassY + dir2 * rMid2).toFixed(1)}`,
      `L ${cx2.toFixed(1)} ${(y2 - dir2 * r2).toFixed(1)}`,
      `Q ${cx2.toFixed(1)} ${y2.toFixed(1)} ${(cx2 + r2).toFixed(1)} ${y2.toFixed(1)}`,
      `L ${x2.toFixed(1)} ${y2.toFixed(1)}`,
    ].join(' ');
  }

  if (Math.abs(y2 - y1) < 1.5) {
    return `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)}`;
  }

  const mx = x1 + (x2 - x1) * 0.5;
  const dir = y2 > y1 ? 1 : -1;
  const r = Math.min(
    9,
    Math.abs(y2 - y1) / 2,
    Math.max(0, (mx - x1) / 2),
    Math.max(0, (x2 - mx) / 2),
  );

  return [
    `M ${x1.toFixed(1)} ${y1.toFixed(1)}`,
    `L ${(mx - r).toFixed(1)} ${y1.toFixed(1)}`,
    `Q ${mx.toFixed(1)} ${y1.toFixed(1)} ${mx.toFixed(1)} ${(y1 + dir * r).toFixed(1)}`,
    `L ${mx.toFixed(1)} ${(y2 - dir * r).toFixed(1)}`,
    `Q ${mx.toFixed(1)} ${y2.toFixed(1)} ${(mx + r).toFixed(1)} ${y2.toFixed(1)}`,
    `L ${x2.toFixed(1)} ${y2.toFixed(1)}`,
  ].join(' ');
}

function measureEdges(): void {
  const world = worldRef.value;
  if (!world) {
    edges.value = [];
    return;
  }

  const scale = viewMode.value === 'canvas' ? zoom.value : 1;
  const wr = world.getBoundingClientRect();
  svgSize.value = {
    width: Math.max(world.offsetWidth, Math.round(wr.width / scale)),
    height: Math.max(world.offsetHeight, Math.round(wr.height / scale)),
  };

  if (edgePairs.value.length === 0) {
    edges.value = [];
    return;
  }

  const colIndexByKey = new Map<string, number>();
  columns.value.forEach((col, colIdx) => {
    for (const node of col) {
      colIndexByKey.set(node.key, colIdx);
    }
  });

  // 预计算每个节点在 world 未缩放局部坐标下的矩形，供跨列避让检查使用
  const localRects = new Map<
    string,
    {left: number; right: number; top: number; bottom: number; height: number}
  >();
  for (const [k, el] of nodeRefs.entries()) {
    const rect = el.getBoundingClientRect();
    localRects.set(k, {
      left: (rect.left - wr.left) / scale,
      right: (rect.right - wr.left) / scale,
      top: (rect.top - wr.top) / scale,
      bottom: (rect.bottom - wr.top) / scale,
      height: rect.height / scale,
    });
  }

  const lineage = hoverLineage.value;
  const segments: DagEdgeSegment[] = [];

  for (const {from, to} of edgePairs.value) {
    const r1 = localRects.get(from.key);
    const r2 = localRects.get(to.key);
    if (!r1 || !r2) {
      continue;
    }

    const x1 = r1.right;
    const y1 = r1.top + r1.height / 2;
    const x2 = r2.left;
    const y2 = r2.top + r2.height / 2;

    const fromCol = colIndexByKey.get(from.key) ?? 0;
    const toCol = colIndexByKey.get(to.key) ?? 0;

    let bypassY: number | null = null;
    if (toCol - fromCol > 1) {
      const corridorMinY = Math.min(y1, y2) - 8;
      const corridorMaxY = Math.max(y1, y2) + 8;
      let hasObstacle = false;
      let obsTop = Number.POSITIVE_INFINITY;
      let obsBottom = Number.NEGATIVE_INFINITY;

      for (let c = fromCol + 1; c < toCol; c += 1) {
        for (const midNode of columns.value[c] ?? []) {
          const mr = localRects.get(midNode.key);
          if (!mr) {
            continue;
          }
          obsTop = Math.min(obsTop, mr.top);
          obsBottom = Math.max(obsBottom, mr.bottom);
          if (mr.bottom >= corridorMinY && mr.top <= corridorMaxY) {
            hasObstacle = true;
          }
        }
      }

      if (hasObstacle && Number.isFinite(obsTop) && Number.isFinite(obsBottom)) {
        const midY = (y1 + y2) / 2;
        const aboveY = obsTop - 16;
        const belowY = obsBottom + 16;
        bypassY =
          aboveY >= 10 && Math.abs(aboveY - midY) <= Math.abs(belowY - midY)
            ? aboveY
            : belowY;
      }
    }

    const edgeId = `${from.key}->${to.key}`;
    const isLineageActive = lineage ? lineage.edges.has(edgeId) : false;
    const isLineageDimmed = lineage ? !isLineageActive : false;
    const active =
      isLineageActive ||
      (!lineage &&
        Boolean(from.expanded || to.expanded || from.active || to.active));

    segments.push({
      id: edgeId,
      fromKey: from.key,
      toKey: to.key,
      d: buildOrthogonalPath(x1, y1, x2, y2, bypassY),
      x1,
      y1,
      x2,
      y2,
      active,
      dimmed: isLineageDimmed,
      tone: nodeTone(from),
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

function setMode(nextMode: 'strip' | 'canvas'): void {
  if (viewMode.value === nextMode) {
    return;
  }
  viewMode.value = nextMode;
  if (nextMode === 'strip') {
    zoom.value = 1;
    panX.value = 0;
    panY.value = 0;
  }
  void nextTick().then(scheduleMeasure);
}

function adjustZoom(delta: number): void {
  const next = Math.min(1.4, Math.max(0.65, Number((zoom.value + delta).toFixed(2))));
  zoom.value = next;
  void nextTick().then(scheduleMeasure);
}

function resetView(): void {
  zoom.value = 1;
  panX.value = 0;
  panY.value = 0;
  void nextTick().then(scheduleMeasure);
}

function handleViewportWheel(event: WheelEvent): void {
  if (viewMode.value !== 'canvas') {
    return;
  }
  if (!event.ctrlKey && !event.metaKey) {
    return;
  }
  event.preventDefault();
  adjustZoom(event.deltaY < 0 ? 0.1 : -0.1);
}

function handlePointerDown(event: PointerEvent): void {
  if (viewMode.value !== 'canvas' || event.button !== 0) {
    return;
  }
  const target = event.target as HTMLElement | null;
  if (target?.closest('.bk-node-card, .bk-step-pill, button')) {
    return;
  }
  isPanning.value = true;
  panStartClientX = event.clientX;
  panStartClientY = event.clientY;
  panOriginX = panX.value;
  panOriginY = panY.value;
  (event.currentTarget as HTMLElement | null)?.setPointerCapture?.(
    event.pointerId,
  );
}

function handlePointerMove(event: PointerEvent): void {
  if (!isPanning.value) {
    return;
  }
  panX.value = panOriginX + (event.clientX - panStartClientX);
  panY.value = panOriginY + (event.clientY - panStartClientY);
}

function handlePointerUp(event: PointerEvent): void {
  if (!isPanning.value) {
    return;
  }
  isPanning.value = false;
  (event.currentTarget as HTMLElement | null)?.releasePointerCapture?.(
    event.pointerId,
  );
}

watch(
  () => [props.nodes, hoveredKey.value, viewMode.value],
  async () => {
    await nextTick();
    scheduleMeasure();
  },
  {deep: true},
);

onMounted(() => {
  void nextTick().then(measureEdges);
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      scheduleMeasure();
    });
    if (viewportRef.value) {
      resizeObserver.observe(viewportRef.value);
    }
    if (worldRef.value) {
      resizeObserver.observe(worldRef.value);
    }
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
    class="bk-pipeline-panel"
    :class="[
      `bk-pipeline-panel--${viewMode}`,
      {'bk-pipeline-panel--editor': variant === 'editor'},
    ]"
    :aria-label="t('workflows.buildkite.stepCanvasAria')"
  >
    <!-- 顶部栏：拓扑概要 + Canvas/Strip 切换 + 缩放复位 + 展开折叠 -->
    <div class="bk-pipeline-toolbar">
      <div class="bk-pipeline-toolbar__left">
        <span
          class="bk-dag-badge"
          :class="{'bk-dag-badge--linear': !hasExplicitDag}"
        >
          <GitFork :size="11" aria-hidden="true" />
          <span>
            {{
              hasExplicitDag
                ? maxParallelLanes > 1
                  ? t('workflows.buildkite.dagParallelBadge', {
                      lanes: maxParallelLanes,
                    })
                  : t('workflows.buildkite.dagBadge')
                : t('workflows.buildkite.linearPipelineBadge')
            }}
          </span>
        </span>

        <span class="bk-step-count-pill">
          {{ t('workflows.buildkite.stepsCountBadge', {count: nodes.length}) }}
        </span>
      </div>

      <div class="bk-pipeline-toolbar__right">
        <!-- 缩放控件（仅 canvas 模式展示） -->
        <div v-if="viewMode === 'canvas'" class="bk-zoom-group">
          <button
            type="button"
            class="bk-tool-icon-btn"
            :title="t('workflows.buildkite.zoomOut')"
            @click="adjustZoom(-0.1)"
          >
            <Minus :size="12" aria-hidden="true" />
          </button>
          <span class="bk-zoom-readout">{{ zoomPercent }}%</span>
          <button
            type="button"
            class="bk-tool-icon-btn"
            :title="t('workflows.buildkite.zoomIn')"
            @click="adjustZoom(0.1)"
          >
            <Plus :size="12" aria-hidden="true" />
          </button>
          <button
            v-if="zoom !== 1 || panX !== 0 || panY !== 0"
            type="button"
            class="bk-tool-icon-btn"
            :title="t('workflows.buildkite.zoomReset')"
            @click="resetView"
          >
            <RotateCcw :size="11" aria-hidden="true" />
          </button>
        </div>

        <!-- 视图切换：Canvas / Strip -->
        <div v-if="allowModeSwitch" class="bk-mode-seg" role="tablist">
          <button
            type="button"
            role="tab"
            :aria-selected="viewMode === 'canvas'"
            class="bk-mode-seg__btn"
            :class="{'bk-mode-seg__btn--active': viewMode === 'canvas'}"
            @click="setMode('canvas')"
          >
            <LayoutGrid :size="11" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.viewCanvas') }}</span>
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="viewMode === 'strip'"
            class="bk-mode-seg__btn"
            :class="{'bk-mode-seg__btn--active': viewMode === 'strip'}"
            @click="setMode('strip')"
          >
            <Rows3 :size="11" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.viewStrip') }}</span>
          </button>
        </div>

        <!-- 展开 / 折叠全部步骤日志（build 模式） -->
        <div v-if="showExpandCollapse" class="bk-step-canvas__controls">
          <button type="button" class="bk-link-btn" @click="emit('expandAll')">
            {{ t('workflows.buildkite.expandAll') }}
          </button>
          <span class="bk-sep">·</span>
          <button type="button" class="bk-link-btn" @click="emit('collapseAll')">
            {{ t('workflows.buildkite.collapseAll') }}
          </button>
        </div>
      </div>
    </div>

    <!-- 画布视口 -->
    <div
      ref="viewportRef"
      class="bk-dag-viewport"
      :class="{
        'bk-dag-viewport--canvas': viewMode === 'canvas',
        'bk-dag-viewport--strip': viewMode === 'strip',
        'bk-dag-viewport--panning': isPanning,
      }"
      @wheel="handleViewportWheel"
      @pointerdown="handlePointerDown"
      @pointermove="handlePointerMove"
      @pointerup="handlePointerUp"
      @pointercancel="handlePointerUp"
      @dblclick="viewMode === 'canvas' && resetView()"
    >
      <div
        ref="worldRef"
        class="bk-dag-world"
        :class="`bk-dag-world--${viewMode}`"
        :style="
          viewMode === 'canvas'
            ? {
                transform: `translate(${panX}px, ${panY}px) scale(${zoom})`,
              }
            : undefined
        "
      >
        <svg
          v-if="edges.length > 0 && svgSize.width > 0"
          class="bk-dag-svg"
          :width="svgSize.width"
          :height="svgSize.height"
          :viewBox="`0 0 ${svgSize.width} ${svgSize.height}`"
          aria-hidden="true"
        >
          <g v-for="edge in edges" :key="edge.id">
            <path
              :d="edge.d"
              class="bk-dag-edge"
              :class="[
                `bk-dag-edge--${edge.tone}`,
                {
                  'bk-dag-edge--active': edge.active,
                  'bk-dag-edge--dimmed': edge.dimmed,
                },
              ]"
            />
            <circle
              v-if="viewMode === 'canvas'"
              :cx="edge.x2 - 1"
              :cy="edge.y2"
              r="2.6"
              class="bk-dag-port-dot"
              :class="[
                `bk-dag-port-dot--${edge.tone}`,
                {
                  'bk-dag-port-dot--active': edge.active,
                  'bk-dag-port-dot--dimmed': edge.dimmed,
                },
              ]"
            />
          </g>
        </svg>

        <div
          class="bk-dag-columns"
          :class="{'bk-dag-columns--canvas': viewMode === 'canvas'}"
        >
          <div
            v-for="(col, colIdx) in columns"
            :key="colIdx"
            class="bk-dag-col"
            :class="{'bk-dag-col--canvas': viewMode === 'canvas'}"
          >
            <!-- Canvas 卡片视图 -->
            <template v-if="viewMode === 'canvas'">
              <button
                v-for="node in col"
                :key="node.key"
                :ref="(el) => setNodeRef(node.key, el)"
                type="button"
                class="bk-node-card"
                :class="[
                  `bk-node-card--${nodeTone(node)}`,
                  {
                    'bk-node-card--active': node.expanded || node.active,
                    'bk-node-card--lineage':
                      hoverLineage?.nodes.has(node.key) ?? false,
                    'bk-node-card--dimmed':
                      hoverLineage ? !hoverLineage.nodes.has(node.key) : false,
                  },
                ]"
                :title="node.title"
                @mouseenter="hoveredKey = node.key"
                @mouseleave="hoveredKey = null"
                @click="emit('select', node.key)"
              >
                <span
                  v-if="incomingKeys.has(node.key)"
                  class="bk-port bk-port--in"
                  aria-hidden="true"
                />
                <span
                  v-if="outgoingKeys.has(node.key)"
                  class="bk-port bk-port--out"
                  aria-hidden="true"
                />

                <div class="bk-node-card__head">
                  <span
                    class="bk-node-card__icon"
                    :class="`bk-node-card__icon--${nodeTone(node)}`"
                  >
                    <Loader2
                      v-if="node.status === 'RUNNING'"
                      :size="13"
                      class="bk-spin"
                      aria-hidden="true"
                    />
                    <AlertTriangle
                      v-else-if="node.status === 'FAILED' && node.continueOnError"
                      :size="13"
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
                    <Terminal
                      v-else-if="variant === 'editor'"
                      :size="12"
                      aria-hidden="true"
                    />
                    <Clock v-else :size="12" aria-hidden="true" />
                  </span>

                  <span class="bk-node-card__title">{{ node.title }}</span>

                  <span
                    v-if="
                      node.durationMs !== null && node.durationMs !== undefined
                    "
                    class="bk-node-card__right"
                  >
                    {{ formatDurationCompact(node.durationMs) }}
                  </span>
                  <span
                    v-else-if="
                      variant === 'editor' &&
                      node.sourceLine !== null &&
                      node.sourceLine !== undefined
                    "
                    class="bk-node-card__right"
                  >
                    L{{ node.sourceLine }}
                  </span>
                </div>

                <div
                  v-if="stepMetaChips(node).length > 0"
                  class="bk-node-card__meta"
                >
                  <span
                    v-for="chip in stepMetaChips(node)"
                    :key="chip.label"
                    class="bk-node-chip"
                    :class="{
                      'bk-node-chip--warn': chip.tone === 'warn',
                    }"
                  >
                    {{ chip.label }}
                  </span>
                </div>
              </button>
            </template>

            <!-- Strip 紧凑胶囊视图 -->
            <template v-else>
              <button
                v-for="node in col"
                :key="node.key"
                :ref="(el) => setNodeRef(node.key, el)"
                type="button"
                class="bk-step-pill"
                :class="[
                  `bk-step-pill--${nodeTone(node)}`,
                  {
                    'bk-step-pill--active': node.expanded || node.active,
                    'bk-step-pill--dimmed':
                      hoverLineage ? !hoverLineage.nodes.has(node.key) : false,
                  },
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
                <AlertTriangle
                  v-else-if="node.status === 'FAILED' && node.continueOnError"
                  :size="13"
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
                <Terminal
                  v-else-if="variant === 'editor'"
                  :size="12"
                  aria-hidden="true"
                />
                <Clock v-else :size="12" aria-hidden="true" />

                <span class="bk-step-pill__name">{{ node.title }}</span>
                <span
                  v-if="
                    node.durationMs !== null && node.durationMs !== undefined
                  "
                  class="bk-step-pill__dur"
                >
                  {{ formatDurationCompact(node.durationMs) }}
                </span>
              </button>
            </template>
          </div>
        </div>
      </div>

      <!-- 空画布自适应提示角标（仅多步且 Canvas 模式缩放偏移后显示快速归位） -->
      <button
        v-if="viewMode === 'canvas' && (zoom !== 1 || panX !== 0 || panY !== 0)"
        type="button"
        class="bk-canvas-fit-fab"
        :title="t('workflows.buildkite.zoomReset')"
        @click.stop="resetView"
      >
        <Maximize2 :size="11" aria-hidden="true" />
        <span>100%</span>
      </button>
    </div>
  </section>
</template>

<style scoped>
.bk-pipeline-panel {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.bk-pipeline-panel--editor {
  border: none;
  border-bottom: 1px solid var(--fl-border-subtle);
  border-radius: 0;
}

.bk-pipeline-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 7px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
}

.bk-pipeline-toolbar__left {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.bk-pipeline-toolbar__right {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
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

.bk-dag-badge--linear {
  border-color: var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
}

.bk-step-count-pill {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-zoom-group {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
}

.bk-tool-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 20px;
  border: none;
  border-radius: calc(var(--fl-radius-sm) - 2px);
  background: transparent;
  color: var(--fl-fg-muted);
  cursor: pointer;
}

.bk-tool-icon-btn:hover {
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
}

.bk-zoom-readout {
  min-width: 36px;
  text-align: center;
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-secondary);
  user-select: none;
}

.bk-mode-seg {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
}

.bk-mode-seg__btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 7px;
  border: none;
  border-radius: calc(var(--fl-radius-sm) - 2px);
  background: transparent;
  color: var(--fl-fg-muted);
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
}

.bk-mode-seg__btn:hover {
  color: var(--fl-fg-primary);
}

.bk-mode-seg__btn--active {
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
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

/* 视口区域 */
.bk-dag-viewport {
  position: relative;
  overflow: auto;
}

.bk-dag-viewport--canvas {
  overflow: auto;
  padding: 16px 20px;
  min-height: 92px;
  max-height: 300px;
  cursor: grab;
  background-color: var(--fl-bg-canvas);
  background-image: radial-gradient(
    circle,
    color-mix(in srgb, var(--fl-border-strong) 45%, transparent) 1px,
    transparent 1px
  );
  background-size: 16px 16px;
}

.bk-dag-viewport--panning {
  cursor: grabbing;
  user-select: none;
}

.bk-dag-viewport--strip {
  padding: 10px 14px;
  background: var(--fl-bg-surface);
}

.bk-dag-world {
  position: relative;
  display: inline-flex;
  align-items: center;
  transform-origin: 0 0;
}

.bk-dag-world--canvas {
  padding: 6px 4px;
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
  stroke-width: 1.65;
  stroke-linecap: round;
  stroke-linejoin: round;
  opacity: 0.78;
  transition:
    stroke var(--fl-transition-fast),
    stroke-width var(--fl-transition-fast),
    opacity var(--fl-transition-fast);
}

.bk-dag-edge--ok {
  stroke: color-mix(in srgb, var(--fl-status-ok) 68%, var(--fl-border-strong));
}

.bk-dag-edge--error {
  stroke: color-mix(in srgb, var(--fl-status-error) 72%, var(--fl-border-strong));
}

.bk-dag-edge--warn {
  stroke: color-mix(in srgb, var(--fl-status-warn) 72%, var(--fl-border-strong));
}

.bk-dag-edge--info {
  stroke: color-mix(in srgb, var(--fl-status-info) 75%, var(--fl-border-strong));
}

.bk-dag-edge--active {
  stroke-width: 2.35;
  opacity: 1;
}

.bk-dag-edge--dimmed {
  opacity: 0.22;
}

.bk-dag-port-dot {
  fill: var(--fl-border-strong);
  opacity: 0.85;
  transition: opacity var(--fl-transition-fast), fill var(--fl-transition-fast);
}

.bk-dag-port-dot--ok {
  fill: var(--fl-status-ok);
}

.bk-dag-port-dot--error {
  fill: var(--fl-status-error);
}

.bk-dag-port-dot--warn {
  fill: var(--fl-status-warn);
}

.bk-dag-port-dot--info {
  fill: var(--fl-status-info);
}

.bk-dag-port-dot--active {
  opacity: 1;
}

.bk-dag-port-dot--dimmed {
  opacity: 0.2;
}

.bk-dag-columns {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 28px;
}

.bk-dag-columns--canvas {
  gap: 44px;
}

.bk-dag-col {
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 8px;
}

.bk-dag-col--canvas {
  gap: 12px;
}

/* Buildkite Canvas 节点卡片 */
.bk-node-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 158px;
  max-width: 224px;
  padding: 8px 11px 8px 12px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  border-left-width: 3px;
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  text-align: left;
  cursor: pointer;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.04);
  transition:
    border-color var(--fl-transition-fast),
    background var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast),
    opacity var(--fl-transition-fast),
    transform var(--fl-transition-fast);
}

.bk-node-card:hover {
  border-color: var(--fl-border-strong);
  box-shadow: 0 3px 8px rgba(0, 0, 0, 0.08);
  transform: translateY(-1px);
}

.bk-node-card--ok {
  border-left-color: var(--fl-status-ok);
}

.bk-node-card--error {
  border-left-color: var(--fl-status-error);
  background: color-mix(in srgb, var(--fl-status-error) 4%, var(--fl-bg-surface));
}

.bk-node-card--warn {
  border-left-color: var(--fl-status-warn);
  background: color-mix(in srgb, var(--fl-status-warn) 4%, var(--fl-bg-surface));
}

.bk-node-card--info {
  border-left-color: var(--fl-status-info);
  background: color-mix(in srgb, var(--fl-status-info) 5%, var(--fl-bg-surface));
}

.bk-node-card--neutral {
  border-left-color: var(--fl-border-strong);
}

.bk-node-card--active,
.bk-node-card--lineage {
  border-color: var(--fl-accent-fg);
  box-shadow: 0 0 0 2px var(--fl-accent-subtle);
}

.bk-node-card--dimmed {
  opacity: 0.42;
}

.bk-port {
  position: absolute;
  top: 50%;
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--fl-bg-surface);
  border: 1.5px solid var(--fl-border-strong);
  transform: translateY(-50%);
  pointer-events: none;
}

.bk-port--in {
  left: -4px;
}

.bk-port--out {
  right: -4px;
}

.bk-node-card__head {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.bk-node-card__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  color: var(--fl-fg-muted);
}

.bk-node-card__icon--ok {
  color: var(--fl-status-ok);
}

.bk-node-card__icon--error {
  color: var(--fl-status-error);
}

.bk-node-card__icon--warn {
  color: var(--fl-status-warn);
}

.bk-node-card__icon--info {
  color: var(--fl-status-info);
}

.bk-node-card__title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.bk-node-card__right {
  flex-shrink: 0;
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

.bk-node-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  padding-left: 20px;
}

.bk-node-chip {
  padding: 0 5px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-muted);
  font-family: var(--fl-font-mono);
  font-size: 10px;
  line-height: 1.5;
}

.bk-node-chip--warn {
  border-color: var(--fl-status-warn-border);
  background: var(--fl-status-warn-bg);
  color: var(--fl-status-warn);
}

/* Strip 紧凑胶囊 */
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
    box-shadow var(--fl-transition-fast),
    opacity var(--fl-transition-fast);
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

.bk-step-pill--warn {
  color: var(--fl-status-warn);
  border-color: color-mix(in srgb, var(--fl-status-warn) 38%, var(--fl-border-subtle));
  background: color-mix(in srgb, var(--fl-status-warn) 6%, var(--fl-bg-surface));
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

.bk-step-pill--dimmed {
  opacity: 0.42;
}

.bk-step-pill__name {
  color: var(--fl-fg-primary);
}

.bk-step-pill__dur {
  font-family: var(--fl-font-mono);
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.bk-canvas-fit-fab {
  position: absolute;
  right: 10px;
  bottom: 10px;
  z-index: 2;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  font-family: var(--fl-font-mono);
  font-size: 11px;
  cursor: pointer;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.1);
}

.bk-canvas-fit-fab:hover {
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-strong);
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
