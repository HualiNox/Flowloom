<script setup lang="ts">
/**
 * 通用无障碍文本输入框组件，支持标签、提示语、错误校验态及前后缀插槽。
 */

import {computed, useId} from 'vue';

interface FlInputProps {
  /** 受控输入值（配合 v-model 使用）。 */
  modelValue: string;
  /** 输入框上方展示的字段标签。 */
  label?: string;
  /** 原生 input type 类型。 */
  type?: 'text' | 'password' | 'email' | 'url';
  /** 移动设备软键盘输入模式提示。 */
  inputmode?: 'text' | 'numeric' | 'email' | 'url';
  /** 占位提示文本。 */
  placeholder?: string;
  /** 浏览器自动填充提示属性。 */
  autocomplete?: string;
  /** 校验错误信息；非空时切换为错误高亮态并绑定 aria-describedby。 */
  error?: string;
  /** 辅助说明文本（无错误时展示）。 */
  hint?: string;
  /** 是否禁用输入。 */
  disabled?: boolean;
  /** 是否必填。 */
  required?: boolean;
  /** 可选自定义 DOM id，未传入时自动生成唯一 id。 */
  id?: string;
  /** 原生表单字段名。 */
  name?: string;
  /** 关联的 datalist 元素 id，用于提供历史输入建议。 */
  list?: string;
}

const props = withDefaults(defineProps<FlInputProps>(), {
  label: undefined,
  type: 'text',
  inputmode: undefined,
  placeholder: '',
  autocomplete: undefined,
  error: undefined,
  hint: undefined,
  disabled: false,
  required: false,
  id: undefined,
  name: undefined,
  list: undefined,
});

const emit = defineEmits<{
  'update:modelValue': [value: string];
  blur: [event: FocusEvent];
}>();

const generatedId = useId();
const inputId = computed(() => props.id ?? `fl-input-${generatedId}`);
const errorId = computed(() => `${inputId.value}-error`);
const hintId = computed(() => `${inputId.value}-hint`);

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

function handleInput(event: Event): void {
  const target = event.target as HTMLInputElement;
  emit('update:modelValue', target.value);
}
</script>

<template>
  <div class="fl-field">
    <label v-if="props.label" :for="inputId" class="fl-field__label">
      <span>{{ props.label }}</span>
    </label>

    <div
      :class="[
        'fl-input-wrap',
        {
          'fl-input-wrap--error': Boolean(props.error),
          'fl-input-wrap--disabled': props.disabled,
        },
      ]"
    >
      <span v-if="$slots.prefix" class="fl-input-wrap__affix">
        <slot name="prefix" />
      </span>

      <input
        :id="inputId"
        :name="props.name"
        :type="props.type"
        :inputmode="props.inputmode"
        :value="props.modelValue"
        :placeholder="props.placeholder"
        :autocomplete="props.autocomplete"
        :list="props.list"
        :disabled="props.disabled"
        :required="props.required"
        :aria-invalid="Boolean(props.error)"
        :aria-describedby="describedBy"
        class="fl-input"
        @input="handleInput"
        @blur="emit('blur', $event)"
      />

      <span v-if="$slots.suffix" class="fl-input-wrap__affix">
        <slot name="suffix" />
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
  gap: 5px;
}

.fl-field__label {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-1);
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.fl-input-wrap {
  display: flex;
  align-items: center;
  gap: var(--fl-space-2);
  height: 2.125rem;
  padding: 0 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  transition:
    border-color var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.fl-input-wrap:hover:not(.fl-input-wrap--disabled) {
  border-color: var(--fl-fg-muted);
}

.fl-input-wrap:focus-within:not(.fl-input-wrap--disabled) {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.fl-input-wrap--error {
  border-color: var(--fl-border-error);
}

.fl-input-wrap--error:hover:not(.fl-input-wrap--disabled) {
  border-color: var(--fl-border-error);
}

.fl-input-wrap--error:focus-within:not(.fl-input-wrap--disabled) {
  border-color: var(--fl-border-error);
  box-shadow: var(--fl-focus-ring-error);
}

.fl-input-wrap--disabled {
  background-color: var(--fl-bg-muted);
  opacity: 0.65;
  cursor: not-allowed;
}

.fl-input-wrap__affix {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
  flex-shrink: 0;
}

.fl-input {
  width: 100%;
  min-width: 0;
  height: 100%;
  border: none;
  background: transparent;
  color: var(--fl-fg-primary);
  font-size: 0.8125rem;
  outline: none;
}

.fl-input::placeholder {
  color: var(--fl-fg-muted);
}

.fl-input:focus-visible {
  box-shadow: none;
}

.fl-input:disabled {
  cursor: not-allowed;
}

.fl-field__error {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-error);
}

.fl-field__hint {
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}
</style>
