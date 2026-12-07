<script setup lang="ts">
/**
 * 通用紧凑状态徽章组件。
 */

interface FlBadgeProps {
  variant?: 'solid' | 'outline' | 'muted';
}

const props = withDefaults(defineProps<FlBadgeProps>(), {
  variant: 'outline',
});
</script>

<template>
  <span :class="['fl-badge', `fl-badge--${props.variant}`]">
    <slot />
  </span>
</template>

<style scoped>
.fl-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 1.25rem;
  padding: 0 7px;
  border-radius: var(--fl-radius-full);
  font-size: 0.71875rem;
  font-weight: 500;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  border: 1px solid transparent;
  white-space: nowrap;
}

.fl-badge--solid {
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
}

.fl-badge--outline {
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-subtle);
}

.fl-badge--muted {
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-secondary);
}
</style>
