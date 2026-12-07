<script setup lang="ts">
/**
 * Buildkite 风格 Agent 标签队列选择器（Agent Tag Queue Selector）：
 * - 支持输入或点选自定义标签（来自设备 tag 字段）及系统隐式标签（os / arch）；
 * - 按与 Core 相同的匹配语义实时预览当前具备活跃 WS 连接的匹配设备数量与主机名。
 */

import {AlertTriangle, CheckCircle2, Plus, Tag, X} from '@lucide/vue';
import {computed, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import type {AgentItem} from '@/api/agent/types';

interface Props {
  modelValue: readonly string[];
  agents: readonly AgentItem[];
  disabled?: boolean;
  placeholder?: string;
}

const props = withDefaults(defineProps<Props>(), {
  disabled: false,
  placeholder: '',
});

const emit = defineEmits<{
  'update:modelValue': [tags: string[]];
}>();

const {t} = useI18n();
const draft = ref<string>('');
const inputRef = ref<HTMLInputElement | null>(null);

const MAX_TAGS = 16;

function extractAgentEffectiveTags(agent: AgentItem): Set<string> {
  const tags = new Set<string>();
  if (agent.tag?.trim()) {
    for (const token of agent.tag.split(/[,;\s]+/)) {
      const normalized = token.trim().toLowerCase();
      if (normalized) {
        tags.add(normalized);
      }
    }
  }
  if (agent.os?.trim()) {
    const os = agent.os.trim().toLowerCase();
    tags.add(os);
    tags.add(`os=${os}`);
  }
  if (agent.arch?.trim()) {
    const arch = agent.arch.trim().toLowerCase();
    tags.add(arch);
    tags.add(`arch=${arch}`);
  }
  return tags;
}

const selectedLower = computed<Set<string>>(
  () => new Set(props.modelValue.map((tag) => tag.trim().toLowerCase())),
);

/** 从当前已注册设备聚合出的可选快捷标签（自定义 tag 优先，其次 os / arch） */
const suggestedTags = computed<string[]>(() => {
  const seen = new Set<string>();
  const custom: string[] = [];
  const system: string[] = [];

  for (const agent of props.agents) {
    if (agent.tag?.trim()) {
      for (const raw of agent.tag.split(/[,;\s]+/)) {
        const trimmed = raw.trim();
        const key = trimmed.toLowerCase();
        if (trimmed && !seen.has(key)) {
          seen.add(key);
          custom.push(trimmed);
        }
      }
    }
  }

  for (const agent of props.agents) {
    const os = agent.os?.trim().toLowerCase();
    if (os && !seen.has(os)) {
      seen.add(os);
      system.push(os);
    }
    const arch = agent.arch?.trim().toLowerCase();
    if (arch && !seen.has(arch)) {
      seen.add(arch);
      system.push(arch);
    }
  }

  return [...custom, ...system].filter(
    (tag) => !selectedLower.value.has(tag.toLowerCase()),
  );
});

/** 满足当前全部标签且处于活跃 WS 连接的在线设备列表 */
const matchedOnlineAgents = computed<AgentItem[]>(() => {
  if (props.modelValue.length === 0) {
    return [];
  }
  const required = props.modelValue
    .map((tag) => tag.trim().toLowerCase())
    .filter(Boolean);
  return props.agents.filter((agent) => {
    if (!agent.online || agent.transport !== 'WS') {
      return false;
    }
    const effective = extractAgentEffectiveTags(agent);
    return required.every((req) => effective.has(req));
  });
});

const matchedHostsPreview = computed<string>(() => {
  const names = matchedOnlineAgents.value
    .slice(0, 3)
    .map((a) => a.hostname?.trim() || a.id.slice(0, 10));
  const extra = matchedOnlineAgents.value.length - names.length;
  return extra > 0 ? `${names.join(', ')} +${extra}` : names.join(', ');
});

function addTagsFromRaw(raw: string): void {
  if (props.disabled) {
    return;
  }
  const tokens = raw
    .split(/[,;\s]+/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0 && s.length <= 64);
  if (tokens.length === 0) {
    return;
  }
  const next = [...props.modelValue];
  const seen = new Set(next.map((tag) => tag.toLowerCase()));
  let changed = false;

  for (const token of tokens) {
    if (next.length >= MAX_TAGS) {
      break;
    }
    const key = token.toLowerCase();
    if (!seen.has(key)) {
      seen.add(key);
      next.push(token);
      changed = true;
    }
  }

  if (changed) {
    emit('update:modelValue', next);
  }
}

function commitDraft(): void {
  if (!draft.value.trim()) {
    draft.value = '';
    return;
  }
  addTagsFromRaw(draft.value);
  draft.value = '';
}

function handleKeydown(event: KeyboardEvent): void {
  if (event.key === 'Enter' || event.key === ',' || event.key === ' ') {
    if (draft.value.trim()) {
      event.preventDefault();
      commitDraft();
    } else if (event.key === 'Enter') {
      event.preventDefault();
    }
    return;
  }
  if (
    event.key === 'Backspace' &&
    draft.value === '' &&
    props.modelValue.length > 0 &&
    !props.disabled
  ) {
    emit('update:modelValue', props.modelValue.slice(0, -1));
  }
}

function removeTag(index: number): void {
  if (props.disabled) {
    return;
  }
  const next = props.modelValue.filter((_, i) => i !== index);
  emit('update:modelValue', next);
}

function pickSuggestion(tag: string): void {
  if (props.disabled) {
    return;
  }
  addTagsFromRaw(tag);
  inputRef.value?.focus();
}
</script>

<template>
  <div class="bk-tag-selector">
    <div
      class="bk-tag-box"
      :class="{'bk-tag-box--disabled': disabled}"
      @click="inputRef?.focus()"
    >
      <span
        v-for="(tag, idx) in modelValue"
        :key="tag"
        class="bk-tag-chip"
      >
        <Tag :size="10" aria-hidden="true" />
        <span class="bk-mono">{{ tag }}</span>
        <button
          type="button"
          class="bk-tag-chip__remove"
          :disabled="disabled"
          :aria-label="t('workflows.buildkite.routing.removeTag', {tag})"
          @click.stop="removeTag(idx)"
        >
          <X :size="11" aria-hidden="true" />
        </button>
      </span>

      <input
        ref="inputRef"
        v-model="draft"
        type="text"
        class="bk-tag-input"
        :disabled="disabled || modelValue.length >= MAX_TAGS"
        :placeholder="
          modelValue.length === 0
            ? placeholder || t('workflows.buildkite.routing.tagsPlaceholder')
            : ''
        "
        @keydown="handleKeydown"
        @blur="commitDraft"
      />
    </div>

    <!-- 快捷标签建议（从在线/已注册设备提取） -->
    <div v-if="suggestedTags.length > 0" class="bk-tag-suggestions">
      <span class="bk-tag-suggestions__label">
        {{ t('workflows.buildkite.routing.availableTags') }}
      </span>
      <button
        v-for="tag in suggestedTags.slice(0, 10)"
        :key="tag"
        type="button"
        class="bk-tag-suggest-btn"
        :disabled="disabled || modelValue.length >= MAX_TAGS"
        @click="pickSuggestion(tag)"
      >
        <Plus :size="10" aria-hidden="true" />
        <span class="bk-mono">{{ tag }}</span>
      </button>
    </div>

    <!-- 实时在线匹配设备预览 -->
    <div v-if="modelValue.length > 0" class="bk-tag-match">
      <template v-if="matchedOnlineAgents.length > 0">
        <CheckCircle2
          :size="13"
          class="bk-tag-match__icon bk-tag-match__icon--ok"
          aria-hidden="true"
        />
        <span class="bk-tag-match__text bk-tag-match__text--ok">
          {{
            t('workflows.buildkite.routing.matchedAgents', {
              count: matchedOnlineAgents.length,
              hosts: matchedHostsPreview,
            })
          }}
        </span>
      </template>
      <template v-else>
        <AlertTriangle
          :size="13"
          class="bk-tag-match__icon bk-tag-match__icon--warn"
          aria-hidden="true"
        />
        <span class="bk-tag-match__text bk-tag-match__text--warn">
          {{ t('workflows.buildkite.routing.noMatchedAgents') }}
        </span>
      </template>
    </div>
    <p v-else class="bk-tag-hint">
      {{ t('workflows.buildkite.routing.tagsHint') }}
    </p>
  </div>
</template>

<style scoped>
.bk-tag-selector {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.bk-tag-box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  min-height: 2.25rem;
  padding: 5px 9px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  cursor: text;
  transition:
    border-color 0.14s ease,
    box-shadow 0.14s ease;
}

.bk-tag-box:focus-within {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.bk-tag-box--disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.bk-tag-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-accent);
  background: var(--fl-accent-soft, rgba(20, 204, 128, 0.12));
  color: var(--fl-accent);
  font-size: 0.6875rem;
  font-weight: 600;
  line-height: 1.4;
}

.bk-tag-chip__remove {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.72;
  cursor: pointer;
}

.bk-tag-chip__remove:hover:not(:disabled) {
  opacity: 1;
}

.bk-tag-input {
  flex: 1;
  min-width: 120px;
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  font-size: 0.75rem;
  line-height: 1.5;
  outline: none;
}

.bk-tag-input::placeholder {
  color: var(--fl-fg-muted);
}

.bk-tag-suggestions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
}

.bk-tag-suggestions__label {
  font-size: 0.6875rem;
  color: var(--fl-fg-muted);
  margin-right: 2px;
}

.bk-tag-suggest-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  border-radius: var(--fl-radius-sm);
  border: 1px dashed var(--fl-border-default);
  background: transparent;
  color: var(--fl-fg-secondary);
  font-size: 0.6875rem;
  cursor: pointer;
  transition:
    border-color 0.12s ease,
    color 0.12s ease,
    background 0.12s ease;
}

.bk-tag-suggest-btn:hover:not(:disabled) {
  border-style: solid;
  border-color: var(--fl-accent);
  color: var(--fl-accent);
  background: var(--fl-bg-hover);
}

.bk-tag-suggest-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.bk-tag-match {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.6875rem;
  line-height: 1.4;
}

.bk-tag-match__icon {
  flex-shrink: 0;
}

.bk-tag-match__icon--ok,
.bk-tag-match__text--ok {
  color: var(--fl-fg-success, #16a34a);
}

.bk-tag-match__icon--warn,
.bk-tag-match__text--warn {
  color: var(--fl-fg-warning, #d97706);
}

.bk-tag-hint {
  margin: 0;
  font-size: 0.6875rem;
  color: var(--fl-fg-muted);
  line-height: 1.45;
}

.bk-mono {
  font-family: var(--fl-font-mono);
}
</style>
