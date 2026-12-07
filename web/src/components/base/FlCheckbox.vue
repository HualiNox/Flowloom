<script setup lang="ts">
/**
 * 通用无障碍单行复选框组件，提供黑白极简勾选样式。
 */

import {Check} from '@lucide/vue';
import {computed, useId} from 'vue';

interface FlCheckboxProps {
  /** 布尔受控状态（配合 v-model 使用）。 */
  modelValue: boolean;
  /** 复选框文本标签。 */
  label: string;
  /** 是否禁用交互。 */
  disabled?: boolean;
  /** 可选自定义 DOM id，未传入时自动生成唯一 id。 */
  id?: string;
  /** 原生表单字段名。 */
  name?: string;
}

const props = withDefaults(defineProps<FlCheckboxProps>(), {
  disabled: false,
  id: undefined,
  name: undefined,
});

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
}>();

const generatedId = useId();
const checkboxId = computed(() => props.id ?? `fl-checkbox-${generatedId}`);

function handleChange(event: Event): void {
  const target = event.target as HTMLInputElement;
  emit('update:modelValue', target.checked);
}
</script>

<template>
  <label
    :for="checkboxId"
    :class="['fl-checkbox', {'fl-checkbox--disabled': props.disabled}]"
  >
    <input
      :id="checkboxId"
      :name="props.name"
      type="checkbox"
      :checked="props.modelValue"
      :disabled="props.disabled"
      class="fl-checkbox__input"
      @change="handleChange"
    />

    <span
      :class="[
        'fl-checkbox__box',
        {'fl-checkbox__box--checked': props.modelValue},
      ]"
      aria-hidden="true"
    >
      <Check v-if="props.modelValue" :size="11" :stroke-width="2.5" />
    </span>

    <span class="fl-checkbox__label">{{ props.label }}</span>
  </label>
</template>

<style scoped>
.fl-checkbox {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
  align-self: flex-start;
  cursor: pointer;
  user-select: none;
}

.fl-checkbox--disabled {
  opacity: 0.65;
  cursor: not-allowed;
}

.fl-checkbox__input {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}

.fl-checkbox__box {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 1rem;
  height: 1rem;
  flex-shrink: 0;
  border-radius: 4px;
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-inverse);
  transition:
    background-color var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast);
}

.fl-checkbox:hover:not(.fl-checkbox--disabled) .fl-checkbox__box {
  border-color: var(--fl-fg-muted);
}

.fl-checkbox__box--checked,
.fl-checkbox:hover:not(.fl-checkbox--disabled) .fl-checkbox__box--checked {
  border-color: var(--fl-bg-inverse);
  background-color: var(--fl-bg-inverse);
}

.fl-checkbox__input:focus-visible + .fl-checkbox__box {
  box-shadow: var(--fl-focus-ring);
}

.fl-checkbox__label {
  font-size: 0.8125rem;
  line-height: 1.4;
  color: var(--fl-fg-secondary);
}
</style>
