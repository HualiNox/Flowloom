<script setup lang="ts">
/**
 * 工程几何风格 Flowloom 品牌标识与名称组件。
 * 支持在深色侧边栏中切换反色（inverted）高对比展示。
 */

interface BrandMarkProps {
  subtitle?: string;
  inverted?: boolean;
}

const props = withDefaults(defineProps<BrandMarkProps>(), {
  subtitle: undefined,
  inverted: false,
});
</script>

<template>
  <div :class="['brand-mark', {'brand-mark--inverted': props.inverted}]">
    <div class="brand-mark__emblem" aria-hidden="true">
      <svg viewBox="0 0 24 24" fill="none" class="brand-mark__svg">
        <path
          d="M5 7.5H19M5 12H15M5 16.5H11"
          stroke="currentColor"
          stroke-width="2.2"
          stroke-linecap="square"
        />
        <circle cx="17.5" cy="16.5" r="1.75" fill="currentColor" />
      </svg>
    </div>
    <div class="brand-mark__text">
      <span class="brand-mark__name">Flowloom</span>
      <span v-if="props.subtitle" class="brand-mark__subtitle">
        {{ props.subtitle }}
      </span>
    </div>
  </div>
</template>

<style scoped>
.brand-mark {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.brand-mark__emblem {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 1.625rem;
  border-radius: var(--fl-radius-sm);
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
  flex-shrink: 0;
}

.brand-mark--inverted .brand-mark__emblem {
  background-color: #ffffff;
  color: #09090b;
}

.brand-mark__svg {
  width: 16px;
  height: 16px;
}

.brand-mark__text {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
}

.brand-mark__name {
  font-size: 0.90625rem;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

.brand-mark--inverted .brand-mark__name {
  color: var(--fl-sidebar-fg);
}

.brand-mark__subtitle {
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
}

.brand-mark--inverted .brand-mark__subtitle {
  color: var(--fl-sidebar-fg-muted);
}
</style>
