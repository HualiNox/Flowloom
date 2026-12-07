<script setup lang="ts">
/**
 * 通用内联提示条组件，支持信息、成功与语义化错误提示。
 */

import {CheckCircle2, Info, ShieldAlert} from '@lucide/vue';

/** 提示条语义级别。 */
export type FlAlertVariant = 'error' | 'info' | 'success';

interface FlAlertProps {
  /** 提示级别：error 使用红色语义提示，success 使用绿色语义提示，info 使用克制中性/蓝色图标提示。 */
  variant?: FlAlertVariant;
  /** 可选加粗标题。 */
  title?: string;
}

const props = withDefaults(defineProps<FlAlertProps>(), {
  variant: 'info',
  title: undefined,
});
</script>

<template>
  <div
    :class="['fl-alert', `fl-alert--${props.variant}`]"
    :role="props.variant === 'error' ? 'alert' : 'status'"
  >
    <span class="fl-alert__icon" aria-hidden="true">
      <ShieldAlert v-if="props.variant === 'error'" :size="15" />
      <CheckCircle2 v-else-if="props.variant === 'success'" :size="15" />
      <Info v-else :size="15" />
    </span>
    <div class="fl-alert__body">
      <p v-if="props.title" class="fl-alert__title">{{ props.title }}</p>
      <div class="fl-alert__message">
        <slot />
      </div>
    </div>
  </div>
</template>

<style scoped>
.fl-alert {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-alert-info-border);
  background-color: var(--fl-alert-info-bg);
  font-size: 0.78125rem;
  line-height: 1.5;
  color: var(--fl-fg-primary);
}

.fl-alert--error {
  border-color: var(--fl-alert-error-border);
  background-color: var(--fl-alert-error-bg);
  color: var(--fl-alert-error-fg);
}

.fl-alert--success {
  border-color: var(--fl-status-ok-border);
  background-color: var(--fl-status-ok-bg);
  color: var(--fl-fg-primary);
}

.fl-alert__icon {
  display: inline-flex;
  align-items: center;
  padding-top: 2px;
  flex-shrink: 0;
  color: var(--fl-status-info);
}

.fl-alert--error .fl-alert__icon {
  color: var(--fl-fg-error);
}

.fl-alert--success .fl-alert__icon {
  color: var(--fl-status-ok);
}

.fl-alert__body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1 1 auto;
}

.fl-alert__title {
  font-weight: 600;
  color: inherit;
}

.fl-alert__message {
  color: var(--fl-fg-secondary);
}

.fl-alert--error .fl-alert__message {
  color: var(--fl-alert-error-fg);
}

.fl-alert--success .fl-alert__message {
  color: var(--fl-fg-primary);
}
</style>
