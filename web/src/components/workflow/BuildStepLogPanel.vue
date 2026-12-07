<script setup lang="ts">
/**
 * Buildkite 风格可折叠步骤日志手风琴 + 暗色 ANSI 终端输出检视器：
 * - 顶部状态条展示步骤状态图标、名称、重试徽标、日志行数与实时耗时（运行中自动跳表）；
 * - 展开后内嵌工具条（步骤内搜索、时间戳开关、自动换行、跟随尾部、复制原始日志、步骤返回值预览）；
 * - 终端日志区统一采用高对比暗色终端面板，支持全量 ANSI SGR 配色与行号，自动区分 `$ command` 系统行、stderr 与 console。
 */

import {
  ArrowDown,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock,
  Code2,
  Copy,
  Loader2,
  Search,
  Slash,
  Square,
  WrapText,
  XCircle,
} from '@lucide/vue';
import {computed, nextTick, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {StepLogChunk, StepStatus, StepTrace} from '@/api/workflow/types';
import {
  assembleLogLines,
  formatAnsiStyleObject,
  type TerminalLogLine,
} from '@/utils/ansiParser';
import {formatDurationCompact} from '@/utils/workflowTemplates';

interface Props {
  stepIndex: number | null;
  title: string;
  trace?: StepTrace | null;
  chunks: StepLogChunk[];
  expanded: boolean;
  isLive?: boolean;
  nowMs?: number;
  dependsOn?: string[];
}

const props = withDefaults(defineProps<Props>(), {
  trace: null,
  isLive: false,
  nowMs: () => Date.now(),
  dependsOn: () => [],
});

const emit = defineEmits<{
  toggle: [];
}>();

const {t} = useI18n();

const logBodyRef = ref<HTMLDivElement | null>(null);
const searchQuery = ref<string>('');
const showTimestamps = ref<boolean>(false);
const wrapLines = ref<boolean>(false);
const followTail = ref<boolean>(true);
const showOutputJson = ref<boolean>(false);
const copied = ref<boolean>(false);

const effectiveStatus = computed<StepStatus | 'PENDING'>(
  () => props.trace?.status ?? 'PENDING',
);

const lines = computed<TerminalLogLine[]>(() => assembleLogLines(props.chunks));

const normalizedQuery = computed<string>(() =>
  searchQuery.value.trim().toLowerCase(),
);

const visibleLines = computed<TerminalLogLine[]>(() => {
  const q = normalizedQuery.value;
  if (!q) {
    return lines.value;
  }
  return lines.value.filter((line) => line.rawText.toLowerCase().includes(q));
});

const durationText = computed<string>(() => {
  if (!props.trace) {
    return '—';
  }
  if (props.trace.durationMs !== null && props.trace.durationMs !== undefined) {
    return formatDurationCompact(props.trace.durationMs);
  }
  if (props.trace.status === 'RUNNING') {
    const startMs = Date.parse(props.trace.startedAt);
    if (!Number.isNaN(startMs)) {
      return formatDurationCompact(Math.max(0, props.nowMs - startMs));
    }
  }
  return '—';
});

const hasStepOutput = computed<boolean>(() =>
  Boolean(props.trace?.output && props.trace.output.trim().length > 0),
);

function formatShortTime(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) {
    return '';
  }
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  const ss = String(d.getSeconds()).padStart(2, '0');
  const ms = String(d.getMilliseconds()).padStart(3, '0');
  return `${hh}:${mm}:${ss}.${ms}`;
}

function scrollToBottom(): void {
  const el = logBodyRef.value;
  if (!el) {
    return;
  }
  el.scrollTop = el.scrollHeight;
}

function handleBodyScroll(): void {
  const el = logBodyRef.value;
  if (!el) {
    return;
  }
  const distFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight;
  followTail.value = distFromBottom <= 28;
}

function jumpToBottom(): void {
  followTail.value = true;
  scrollToBottom();
}

async function copyRawLogs(): Promise<void> {
  const raw = lines.value.map((l) => l.rawText).join('\n');
  if (!raw) {
    return;
  }
  try {
    await navigator.clipboard.writeText(raw);
    copied.value = true;
    setTimeout(() => {
      copied.value = false;
    }, 1600);
  } catch {
    // 忽略剪贴板权限拒绝
  }
}

watch(
  () => [lines.value.length, props.expanded],
  async ([_len, isExp]) => {
    if (isExp && followTail.value && (props.isLive || effectiveStatus.value === 'RUNNING')) {
      await nextTick();
      scrollToBottom();
    }
  },
);
</script>

<template>
  <section
    class="bk-step-card"
    :class="[
      `bk-step-card--${effectiveStatus.toLowerCase()}`,
      {'bk-step-card--expanded': expanded},
    ]"
  >
    <button
      type="button"
      class="bk-step-card__header"
      :aria-expanded="expanded"
      @click="emit('toggle')"
    >
      <span class="bk-step-card__left">
        <ChevronDown
          v-if="expanded"
          :size="15"
          class="bk-step-card__chevron"
          aria-hidden="true"
        />
        <ChevronRight
          v-else
          :size="15"
          class="bk-step-card__chevron"
          aria-hidden="true"
        />

        <span
          class="bk-step-card__status-icon"
          :class="`bk-step-card__status-icon--${effectiveStatus.toLowerCase()}`"
        >
          <Loader2
            v-if="effectiveStatus === 'RUNNING'"
            :size="15"
            class="bk-spin"
            aria-hidden="true"
          />
          <CheckCircle2
            v-else-if="effectiveStatus === 'SUCCEEDED'"
            :size="15"
            aria-hidden="true"
          />
          <XCircle
            v-else-if="effectiveStatus === 'FAILED'"
            :size="15"
            aria-hidden="true"
          />
          <Slash
            v-else-if="effectiveStatus === 'SKIPPED'"
            :size="14"
            aria-hidden="true"
          />
          <Square
            v-else-if="effectiveStatus === 'CANCELLED'"
            :size="13"
            aria-hidden="true"
          />
          <Clock v-else :size="14" aria-hidden="true" />
        </span>

        <span v-if="stepIndex !== null" class="bk-step-card__index">
          #{{ stepIndex + 1 }}
        </span>
        <span class="bk-step-card__title">{{ title }}</span>

        <span
          v-if="dependsOn && dependsOn.length > 0"
          class="bk-step-card__pill bk-step-card__pill--dep"
        >
          ← {{ dependsOn.join(', ') }}
        </span>

        <span
          v-if="trace && trace.attempts > 1"
          class="bk-step-card__pill bk-step-card__pill--warn"
        >
          {{ t('workflows.steps.retried', {count: trace.attempts - 1}) }}
        </span>

        <span
          v-if="trace?.errorMessage && !expanded"
          class="bk-step-card__err-preview"
        >
          {{ trace.errorMessage }}
        </span>
      </span>

      <span class="bk-step-card__right">
        <span v-if="lines.length > 0" class="bk-step-card__meta">
          {{ t('workflows.buildkite.logLinesCount', {count: lines.length}) }}
        </span>
        <span class="bk-step-card__duration">{{ durationText }}</span>
      </span>
    </button>

    <div v-if="expanded" class="bk-step-card__panel">
      <div v-if="trace?.errorMessage" class="bk-step-card__error-bar">
        <XCircle :size="14" aria-hidden="true" />
        <span>{{ trace.errorMessage }}</span>
      </div>

      <div class="bk-log-toolbar">
        <div class="bk-log-search">
          <Search :size="12" class="bk-log-search__icon" aria-hidden="true" />
          <input
            v-model="searchQuery"
            type="search"
            class="bk-log-search__input"
            :placeholder="t('workflows.buildkite.searchLogsPlaceholder')"
          />
          <span v-if="normalizedQuery" class="bk-log-search__count">
            {{ visibleLines.length }}/{{ lines.length }}
          </span>
        </div>

        <div class="bk-log-toolbar__actions">
          <button
            type="button"
            class="bk-tool-btn"
            :class="{'bk-tool-btn--active': showTimestamps}"
            :title="t('workflows.buildkite.toggleTimestamps')"
            @click="showTimestamps = !showTimestamps"
          >
            <Clock :size="12" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.timestampsShort') }}</span>
          </button>

          <button
            type="button"
            class="bk-tool-btn"
            :class="{'bk-tool-btn--active': wrapLines}"
            :title="t('workflows.buildkite.toggleWrap')"
            @click="wrapLines = !wrapLines"
          >
            <WrapText :size="12" aria-hidden="true" />
            <span>{{ t('workflows.buildkite.wrapShort') }}</span>
          </button>

          <button
            v-if="hasStepOutput"
            type="button"
            class="bk-tool-btn"
            :class="{'bk-tool-btn--active': showOutputJson}"
            @click="showOutputJson = !showOutputJson"
          >
            <Code2 :size="12" aria-hidden="true" />
            <span>{{ t('workflows.steps.outputLabel') }}</span>
          </button>

          <button
            type="button"
            class="bk-tool-btn"
            :disabled="lines.length === 0"
            @click="copyRawLogs"
          >
            <Check v-if="copied" :size="12" aria-hidden="true" />
            <Copy v-else :size="12" aria-hidden="true" />
            <span>
              {{
                copied
                  ? t('workflows.steps.copied')
                  : t('workflows.steps.copy')
              }}
            </span>
          </button>
        </div>
      </div>

      <div v-if="showOutputJson && trace?.output" class="bk-step-output-drawer">
        <div class="bk-step-output-drawer__label">
          {{ t('workflows.steps.outputLabel') }}
        </div>
        <pre class="bk-step-output-drawer__code">{{ trace.output }}</pre>
      </div>

      <div class="bk-terminal-wrap">
        <div
          ref="logBodyRef"
          class="bk-terminal"
          :class="{'bk-terminal--wrap': wrapLines}"
          @scroll="handleBodyScroll"
        >
          <div v-if="visibleLines.length === 0" class="bk-terminal__empty">
            <template v-if="normalizedQuery">
              {{ t('workflows.buildkite.noMatchingLogLines') }}
            </template>
            <template v-else-if="effectiveStatus === 'RUNNING'">
              {{ t('workflows.buildkite.waitingForOutput') }}
            </template>
            <template v-else-if="effectiveStatus === 'SKIPPED'">
              {{ t('workflows.steps.skippedHint') }}
            </template>
            <template v-else>
              {{ t('workflows.buildkite.noStepLogs') }}
            </template>
          </div>

          <div
            v-for="line in visibleLines"
            :key="`${line.lineNo}-${line.seq}`"
            class="bk-log-line"
            :class="`bk-log-line--${line.stream.toLowerCase()}`"
          >
            <span class="bk-log-line__no">{{ line.lineNo }}</span>
            <span v-if="showTimestamps" class="bk-log-line__ts">
              {{ formatShortTime(line.timestamp) }}
            </span>
            <span class="bk-log-line__content">
              <template v-if="line.segments.length > 0">
                <span
                  v-for="(seg, idx) in line.segments"
                  :key="idx"
                  :style="formatAnsiStyleObject(seg.style)"
                >{{ seg.text }}</span>
              </template>
              <template v-else>&nbsp;</template>
            </span>
          </div>
        </div>

        <button
          v-if="!followTail && (isLive || effectiveStatus === 'RUNNING') && lines.length > 8"
          type="button"
          class="bk-jump-bottom"
          @click="jumpToBottom"
        >
          <ArrowDown :size="12" aria-hidden="true" />
          <span>{{ t('workflows.buildkite.jumpToBottom') }}</span>
        </button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.bk-step-card {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  overflow: hidden;
  transition: border-color var(--fl-transition-fast);
}

.bk-step-card--failed {
  border-color: var(--fl-status-error-border);
}

.bk-step-card--running {
  border-color: var(--fl-status-info-border);
}

.bk-step-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 10px 14px;
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  text-align: left;
  cursor: pointer;
  transition: background var(--fl-transition-fast);
}

.bk-step-card__header:hover {
  background: var(--fl-bg-hover);
}

.bk-step-card--expanded .bk-step-card__header {
  border-bottom: 1px solid var(--fl-border-subtle);
}

.bk-step-card__left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.bk-step-card__chevron {
  flex-shrink: 0;
  color: var(--fl-fg-muted);
}

.bk-step-card__status-icon {
  display: inline-flex;
  align-items: center;
  flex-shrink: 0;
}

.bk-step-card__status-icon--succeeded {
  color: var(--fl-status-ok);
}

.bk-step-card__status-icon--failed {
  color: var(--fl-status-error);
}

.bk-step-card__status-icon--running {
  color: var(--fl-status-info);
}

.bk-step-card__status-icon--skipped,
.bk-step-card__status-icon--cancelled,
.bk-step-card__status-icon--pending {
  color: var(--fl-status-neutral);
}

.bk-step-card__index {
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  color: var(--fl-fg-muted);
  flex-shrink: 0;
}

.bk-step-card__title {
  font-size: 0.8125rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-step-card__pill {
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  font-size: 0.6875rem;
  font-weight: 500;
  flex-shrink: 0;
}

.bk-step-card__pill--warn {
  background: var(--fl-status-warn-bg);
  color: var(--fl-status-warn);
  border: 1px solid var(--fl-status-warn-border);
}

.bk-step-card__pill--dep {
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-muted);
  border: 1px solid var(--fl-border-subtle);
  font-family: var(--fl-font-mono);
  max-width: 240px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bk-step-card__err-preview {
  font-size: 0.75rem;
  color: var(--fl-status-error);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  margin-left: 6px;
}

.bk-step-card__right {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-shrink: 0;
}

.bk-step-card__meta {
  font-size: 0.6875rem;
  color: var(--fl-fg-muted);
  font-variant-numeric: tabular-nums;
}

.bk-step-card__duration {
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  color: var(--fl-fg-secondary);
  font-variant-numeric: tabular-nums;
  min-width: 56px;
  text-align: right;
}

.bk-step-card__error-bar {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 14px;
  background: var(--fl-alert-error-bg);
  border-bottom: 1px solid var(--fl-alert-error-border);
  color: var(--fl-alert-error-fg);
  font-size: 0.75rem;
  font-family: var(--fl-font-mono);
  line-height: 1.5;
  word-break: break-word;
}

.bk-log-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 6px 12px;
  background: #161b22;
  border-bottom: 1px solid #262c36;
}

.bk-log-search {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid #30363d;
  background: #0d1117;
  min-width: 190px;
}

.bk-log-search__icon {
  color: #7d8590;
  flex-shrink: 0;
}

.bk-log-search__input {
  border: none;
  background: transparent;
  color: #e6edf3;
  font-size: 0.75rem;
  outline: none;
  width: 150px;
}

.bk-log-search__input::placeholder {
  color: #6e7681;
}

.bk-log-search__count {
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  color: #8b949e;
}

.bk-log-toolbar__actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.bk-tool-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid #30363d;
  background: #21262d;
  color: #c9d1d9;
  font-size: 0.6875rem;
  cursor: pointer;
  transition:
    background var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.bk-tool-btn:hover:not(:disabled) {
  background: #30363d;
  color: #f0f6fc;
}

.bk-tool-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.bk-tool-btn--active {
  background: rgba(45, 212, 191, 0.16);
  border-color: rgba(45, 212, 191, 0.48);
  color: #5eead4;
}

.bk-step-output-drawer {
  padding: 10px 14px;
  background: #11161d;
  border-bottom: 1px solid #262c36;
}

.bk-step-output-drawer__label {
  font-size: 0.6875rem;
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  color: #8b949e;
  margin-bottom: 6px;
}

.bk-step-output-drawer__code {
  margin: 0;
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  line-height: 1.5;
  color: #79c0ff;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 180px;
  overflow: auto;
}

.bk-terminal-wrap {
  position: relative;
  background: #0d1117;
}

.bk-terminal {
  max-height: 460px;
  overflow: auto;
  padding: 8px 0;
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  line-height: 1.58;
  color: #e6edf3;
}

.bk-terminal__empty {
  padding: 18px 16px;
  color: #7d8590;
  font-size: 0.75rem;
}

.bk-log-line {
  display: flex;
  align-items: flex-start;
  padding: 0 14px 0 0;
  min-height: 19px;
  border-left: 2px solid transparent;
}

.bk-log-line:hover {
  background: rgba(255, 255, 255, 0.04);
}

.bk-log-line--system {
  background: rgba(45, 212, 191, 0.06);
  border-left-color: #2dd4bf;
  color: #5eead4;
  font-weight: 600;
}

.bk-log-line--stderr {
  border-left-color: rgba(248, 81, 73, 0.65);
  background: rgba(248, 81, 73, 0.04);
}

.bk-log-line--console {
  border-left-color: rgba(210, 153, 34, 0.55);
  color: #c9d1d9;
}

.bk-log-line__no {
  flex-shrink: 0;
  width: 46px;
  padding-right: 12px;
  text-align: right;
  color: #484f58;
  user-select: none;
  font-variant-numeric: tabular-nums;
}

.bk-log-line__ts {
  flex-shrink: 0;
  padding-right: 10px;
  color: #6e7681;
  user-select: none;
  font-variant-numeric: tabular-nums;
}

.bk-log-line__content {
  flex: 1;
  min-width: 0;
  white-space: pre;
}

.bk-terminal--wrap .bk-log-line__content {
  white-space: pre-wrap;
  word-break: break-word;
}

.bk-jump-bottom {
  position: absolute;
  right: 16px;
  bottom: 12px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border-radius: var(--fl-radius-full);
  border: 1px solid rgba(45, 212, 191, 0.45);
  background: rgba(13, 17, 23, 0.92);
  color: #5eead4;
  font-size: 0.6875rem;
  font-weight: 500;
  cursor: pointer;
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.45);
}

.bk-jump-bottom:hover {
  background: #161b22;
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
</style>
