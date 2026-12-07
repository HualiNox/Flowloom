<script setup lang="ts">
/**
 * 引导任务流中的可折叠配置选项卡组件。
 * 支持序号/完成态指示、恒定高度的头部副标题/摘要展示、依赖未就绪时的禁用锁定态，
 * 并通过 FlCollapse 提供平滑展开/收起过渡动画。
 */

import {Check, ChevronDown} from '@lucide/vue';
import {computed, useId} from 'vue';
import FlCollapse from '@/components/base/FlCollapse.vue';

interface BootstrapStepCardProps {
  /** 步骤展示序号（从 1 开始）。 */
  stepNumber: number;
  /** 选项卡标题。 */
  title: string;
  /** 默认展示在标题下方的简短说明。 */
  subtitle?: string;
  /** 步骤完成后的摘要信息；存在时替代默认说明展示，不随展开/收起切换。 */
  summary?: string | null;
  /** 当前步骤是否已完成配置。 */
  completed?: boolean;
  /** 当前选项卡是否处于展开态。 */
  expanded: boolean;
  /** 前置步骤未完成或当前阶段不可编辑时锁定交互。 */
  disabled?: boolean;
  /** 右侧附加状态提示文案（如“需先完成前置配置”）。 */
  statusText?: string;
}

const props = withDefaults(defineProps<BootstrapStepCardProps>(), {
  subtitle: undefined,
  summary: null,
  completed: false,
  disabled: false,
  statusText: undefined,
});

const emit = defineEmits<{
  /** 用户点击头部切换展开/收起时派发。 */
  toggle: [];
}>();

const generatedId = useId();
const panelId = computed(() => `bootstrap-step-panel-${generatedId}`);
const headerHint = computed(() => props.summary || props.subtitle || null);

function handleToggle(): void {
  if (props.disabled) {
    return;
  }
  emit('toggle');
}
</script>

<template>
  <section
    :class="[
      'step-card',
      {
        'step-card--expanded': props.expanded,
        'step-card--completed': props.completed,
        'step-card--disabled': props.disabled,
      },
    ]"
  >
    <button
      type="button"
      class="step-card__header"
      :aria-expanded="props.expanded"
      :aria-controls="panelId"
      :disabled="props.disabled"
      @click="handleToggle"
    >
      <span class="step-card__leading">
        <span
          :class="[
            'step-card__index',
            {
              'step-card__index--completed': props.completed,
              'step-card__index--active': props.expanded && !props.completed,
            },
          ]"
          aria-hidden="true"
        >
          <Check v-if="props.completed" :size="13" :stroke-width="2.5" />
          <span v-else>{{ props.stepNumber }}</span>
        </span>

        <span class="step-card__titles">
          <span class="step-card__title">{{ props.title }}</span>
          <span
            v-if="headerHint"
            :class="[
              'step-card__hint',
              {'step-card__hint--summary': Boolean(props.summary)},
            ]"
          >
            {{ headerHint }}
          </span>
        </span>
      </span>

      <span class="step-card__trailing">
        <span v-if="props.statusText" class="step-card__status">
          {{ props.statusText }}
        </span>
        <ChevronDown
          v-if="!props.disabled"
          :size="16"
          :class="[
            'step-card__chevron',
            {'step-card__chevron--open': props.expanded},
          ]"
          aria-hidden="true"
        />
      </span>
    </button>

    <FlCollapse :id="panelId" :expanded="props.expanded">
      <div class="step-card__body">
        <slot />
      </div>
    </FlCollapse>
  </section>
</template>

<style scoped>
.step-card {
  width: 100%;
  overflow: hidden;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  transition:
    border-color var(--fl-transition-base),
    box-shadow var(--fl-transition-base),
    background-color var(--fl-transition-base),
    opacity var(--fl-transition-base);
}

.step-card--expanded {
  border-color: var(--fl-border-default);
  box-shadow: var(--fl-shadow-card);
}

.step-card--disabled {
  background-color: var(--fl-bg-subtle);
  opacity: 0.7;
}

.step-card__header {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-4);
  padding: var(--fl-space-4) var(--fl-space-5);
  text-align: left;
  cursor: pointer;
  transition: background-color var(--fl-transition-fast);
}

.step-card:not(.step-card--expanded):not(.step-card--disabled)
  .step-card__header:hover {
  background-color: var(--fl-bg-subtle);
}

.step-card--disabled .step-card__header {
  cursor: not-allowed;
}

.step-card__leading {
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  min-width: 0;
}

.step-card__index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 1.5rem;
  flex-shrink: 0;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-muted);
  font-size: 0.75rem;
  font-weight: 600;
  transition:
    background-color var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.step-card__index--active {
  border-color: var(--fl-border-strong);
  color: var(--fl-fg-primary);
}

.step-card__index--completed {
  border-color: var(--fl-bg-inverse);
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
}

.step-card__titles {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.step-card__title {
  font-size: 0.9375rem;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.step-card__hint {
  font-size: 0.8125rem;
  line-height: 1.45;
  color: var(--fl-fg-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.step-card__hint--summary {
  color: var(--fl-fg-muted);
}

.step-card__trailing {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
  flex-shrink: 0;
}

.step-card__status {
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
  white-space: nowrap;
}

.step-card__chevron {
  color: var(--fl-fg-muted);
  transition: transform var(--fl-transition-base);
}

.step-card__chevron--open {
  transform: rotate(180deg);
}

.step-card__body {
  padding: var(--fl-space-5);
  border-top: 1px solid var(--fl-border-subtle);
}

@media (max-width: 480px) {
  .step-card__header {
    padding: var(--fl-space-4);
  }

  .step-card__body {
    padding: var(--fl-space-4);
  }
}
</style>
