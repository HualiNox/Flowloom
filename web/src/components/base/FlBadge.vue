<script setup lang="ts">
/**
 * 通用黑白状态徽章组件。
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
  gap: 6px;
  height: 24px;
  padding: 0 10px;
  border-radius: var(--fl-radius-full);
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.01em;
  border: 1px solid transparent;
}

.fl-badge--solid {
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
}

.fl-badge--outline {
  background-color: transparent;
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-default);
}

.fl-badge--muted {
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-secondary);
}
</style>
