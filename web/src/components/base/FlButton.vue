<script setup lang="ts">
/**
 * 通用工程化按钮组件，支持 primary、secondary、ghost 与 danger 变体及加载状态。
 */

import {LoaderCircle} from '@lucide/vue';

/** 按钮视觉变体类型。 */
export type FlButtonVariant = 'primary' | 'secondary' | 'ghost' | 'danger';
/** 按钮尺寸规格。 */
export type FlButtonSize = 'sm' | 'md' | 'lg';

interface FlButtonProps {
  /** 按钮视觉样式，默认主反色按钮（primary）。 */
  variant?: FlButtonVariant;
  /** 按钮高度与内边距规格。 */
  size?: FlButtonSize;
  /** 原生 button type 属性。 */
  type?: 'button' | 'submit' | 'reset';
  /** 是否处于异步加载态；为 true 时自动禁用点击并显示旋转指示器。 */
  loading?: boolean;
  /** 是否禁用交互。 */
  disabled?: boolean;
  /** 是否撑满父容器宽度。 */
  block?: boolean;
  /** 仅图标按钮时补充的无障碍名称。 */
  ariaLabel?: string;
}

const props = withDefaults(defineProps<FlButtonProps>(), {
  variant: 'primary',
  size: 'md',
  type: 'button',
  loading: false,
  disabled: false,
  block: false,
  ariaLabel: undefined,
});
</script>

<template>
  <button
    :type="props.type"
    :disabled="props.disabled || props.loading"
    :aria-busy="props.loading"
    :aria-label="props.ariaLabel"
    :class="[
      'fl-button',
      `fl-button--${props.variant}`,
      `fl-button--${props.size}`,
      {'fl-button--block': props.block},
    ]"
  >
    <LoaderCircle
      v-if="props.loading"
      class="fl-button__spinner"
      :size="14"
      aria-hidden="true"
    />
    <span class="fl-button__content">
      <slot />
    </span>
  </button>
</template>

<style scoped>
.fl-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  border-radius: var(--fl-radius-md);
  border: 1px solid transparent;
  font-weight: 500;
  letter-spacing: -0.005em;
  cursor: pointer;
  white-space: nowrap;
  user-select: none;
  transition:
    background-color var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    color var(--fl-transition-fast),
    opacity var(--fl-transition-fast);
}

.fl-button:disabled {
  opacity: 0.48;
  cursor: not-allowed;
}

/* 紧凑工程化尺寸规格 */
.fl-button--sm {
  height: 1.75rem;
  padding: 0 10px;
  font-size: 0.78125rem;
}

.fl-button--md {
  height: 2rem;
  padding: 0 12px;
  font-size: 0.8125rem;
}

.fl-button--lg {
  height: 2.375rem;
  padding: 0 16px;
  font-size: 0.84375rem;
}

/* 视觉变体 */
.fl-button--primary {
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
  border-color: var(--fl-bg-inverse);
}

.fl-button--primary:hover:not(:disabled) {
  background-color: var(--fl-bg-inverse-hover);
  border-color: var(--fl-bg-inverse-hover);
}

.fl-button--secondary {
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-default);
  box-shadow: var(--fl-shadow-card);
}

.fl-button--secondary:hover:not(:disabled) {
  background-color: var(--fl-bg-hover);
  border-color: var(--fl-fg-muted);
}

.fl-button--ghost {
  background-color: transparent;
  color: var(--fl-fg-secondary);
  border-color: transparent;
}

.fl-button--ghost:hover:not(:disabled) {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.fl-button--danger {
  background-color: var(--fl-alert-error-bg);
  color: var(--fl-alert-error-fg);
  border-color: var(--fl-alert-error-border);
}

.fl-button--danger:hover:not(:disabled) {
  background-color: var(--fl-fg-error);
  color: #ffffff;
  border-color: var(--fl-fg-error);
}

.fl-button--block {
  width: 100%;
}

.fl-button__content {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.fl-button__spinner {
  animation: fl-spin 0.8s linear infinite;
}

@keyframes fl-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
