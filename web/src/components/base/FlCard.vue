<script setup lang="ts">
/**
 * 通用黑白极简卡片容器组件，提供 header、默认内容区与 footer 插槽。
 */

interface FlCardProps {
  padding?: 'md' | 'lg';
  elevated?: boolean;
}

const props = withDefaults(defineProps<FlCardProps>(), {
  padding: 'lg',
  elevated: true,
});
</script>

<template>
  <section
    :class="[
      'fl-card',
      `fl-card--${props.padding}`,
      {'fl-card--elevated': props.elevated},
    ]"
  >
    <header v-if="$slots.header" class="fl-card__header">
      <slot name="header" />
    </header>
    <div class="fl-card__body">
      <slot />
    </div>
    <footer v-if="$slots.footer" class="fl-card__footer">
      <slot name="footer" />
    </footer>
  </section>
</template>

<style scoped>
.fl-card {
  width: 100%;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  transition:
    background-color var(--fl-transition-base),
    border-color var(--fl-transition-base);
}

.fl-card--elevated {
  box-shadow: var(--fl-shadow-card);
}

.fl-card--md {
  padding: var(--fl-space-5);
}

.fl-card--lg {
  padding: var(--fl-space-8);
}

.fl-card__header {
  margin-bottom: var(--fl-space-6);
}

.fl-card__footer {
  margin-top: var(--fl-space-6);
  padding-top: var(--fl-space-5);
  border-top: 1px solid var(--fl-border-subtle);
}

@media (max-width: 480px) {
  .fl-card--lg {
    padding: var(--fl-space-6);
  }
}
</style>
