<script setup lang="ts">
/**
 * 黑白几何风格 Flowloom 品牌标识与名称组件。
 */

interface BrandMarkProps {
  subtitle?: string;
}

const props = withDefaults(defineProps<BrandMarkProps>(), {
  subtitle: undefined,
});
</script>

<template>
  <div class="brand-mark">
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
  gap: var(--fl-space-3);
}

.brand-mark__emblem {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: var(--fl-radius-md);
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
  flex-shrink: 0;
}

.brand-mark__svg {
  width: 20px;
  height: 20px;
}

.brand-mark__text {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
}

.brand-mark__name {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

.brand-mark__subtitle {
  font-size: 12px;
  color: var(--fl-fg-muted);
}
</style>
