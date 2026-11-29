<script setup lang="ts">
/**
 * 通用无障碍下拉选择框组件，视觉风格与 FlInput 保持一致，
 * 支持标签、前缀插槽、错误校验态与辅助提示文本。
 */

import {ChevronDown} from '@lucide/vue';
import {computed, useId} from 'vue';

/** 下拉选项条目结构。 */
export interface FlSelectOption {
  readonly value: string;
  readonly label: string;
  readonly disabled?: boolean;
}

interface FlSelectProps {
  /** 当前选中项的值（配合 v-model 使用）。 */
  modelValue: string;
  /** 可选选项列表。 */
  options: readonly FlSelectOption[];
  /** 字段标签。 */
  label?: string;
  /** 校验错误信息；非空时切换为错误高亮态并绑定 aria-describedby。 */
  error?: string;
  /** 辅助说明文本（无错误时展示）。 */
  hint?: string;
  /** 是否禁用选择。 */
  disabled?: boolean;
  /** 是否必填。 */
  required?: boolean;
  /** 可选自定义 DOM id，未传入时自动生成唯一 id。 */
  id?: string;
  /** 原生表单字段名。 */
  name?: string;
}

const props = withDefaults(defineProps<FlSelectProps>(), {
  label: undefined,
  error: undefined,
  hint: undefined,
  disabled: false,
  required: false,
  id: undefined,
  name: undefined,
});

const emit = defineEmits<{
  'update:modelValue': [value: string];
}>();

const generatedId = useId();
const selectId = computed(() => props.id ?? `fl-select-${generatedId}`);
const errorId = computed(() => `${selectId.value}-error`);
const hintId = computed(() => `${selectId.value}-hint`);

// 优先将错误信息关联到 aria-describedby，便于读屏器及时播报校验失败原因
const describedBy = computed(() => {
  if (props.error) {
    return errorId.value;
  }
  if (props.hint) {
    return hintId.value;
  }
  return undefined;
});

function handleChange(event: Event): void {
  const target = event.target as HTMLSelectElement;
  emit('update:modelValue', target.value);
}
</script>

<template>
  <div class="fl-field">
    <label v-if="props.label" :for="selectId" class="fl-field__label">
      <span>{{ props.label }}</span>
    </label>

    <div
      :class="[
        'fl-select-wrap',
        {
          'fl-select-wrap--error': Boolean(props.error),
          'fl-select-wrap--disabled': props.disabled,
        },
      ]"
    >
      <span v-if="$slots.prefix" class="fl-select-wrap__affix">
        <slot name="prefix" />
      </span>

      <select
        :id="selectId"
        :name="props.name"
        :value="props.modelValue"
        :disabled="props.disabled"
        :required="props.required"
        :aria-invalid="Boolean(props.error)"
        :aria-describedby="describedBy"
        class="fl-select"
        @change="handleChange"
      >
        <option
          v-for="option in props.options"
          :key="option.value"
          :value="option.value"
          :disabled="option.disabled"
        >
          {{ option.label }}
        </option>
      </select>

      <span class="fl-select-wrap__chevron" aria-hidden="true">
        <ChevronDown :size="15" />
      </span>
    </div>

    <p v-if="props.error" :id="errorId" class="fl-field__error" role="alert">
      {{ props.error }}
    </p>
    <p v-else-if="props.hint" :id="hintId" class="fl-field__hint">
      {{ props.hint }}
    </p>
  </div>
</template>

<style scoped>
.fl-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.fl-field__label {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-1);
  font-size: 13px;
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.fl-select-wrap {
  position: relative;
  display: flex;
  align-items: center;
  gap: var(--fl-space-2);
  height: 42px;
  padding: 0 var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  transition:
    border-color var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.fl-select-wrap:hover:not(.fl-select-wrap--disabled) {
  border-color: var(--fl-fg-muted);
}

.fl-select-wrap:focus-within:not(.fl-select-wrap--disabled) {
  border-color: var(--fl-border-strong);
  box-shadow: var(--fl-focus-ring);
}

.fl-select-wrap--error {
  border-color: var(--fl-border-error);
}

.fl-select-wrap--error:hover:not(.fl-select-wrap--disabled) {
  border-color: var(--fl-border-error);
}

.fl-select-wrap--error:focus-within:not(.fl-select-wrap--disabled) {
  border-color: var(--fl-border-error);
  box-shadow: var(--fl-focus-ring-error);
}

.fl-select-wrap--disabled {
  background-color: var(--fl-bg-muted);
  opacity: 0.65;
  cursor: not-allowed;
}

.fl-select-wrap__affix {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
  flex-shrink: 0;
}

.fl-select {
  width: 100%;
  min-width: 0;
  height: 100%;
  padding-right: 22px;
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  font-size: 14px;
  outline: none;
  appearance: none;
  cursor: pointer;
}

.fl-select:focus-visible {
  box-shadow: none;
}

.fl-select:disabled {
  cursor: not-allowed;
}

.fl-select-wrap__chevron {
  position: absolute;
  right: var(--fl-space-3);
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
  pointer-events: none;
}

.fl-field__error {
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-fg-error);
}

.fl-field__hint {
  font-size: 12px;
  color: var(--fl-fg-muted);
}
</style>
