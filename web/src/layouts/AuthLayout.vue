<script setup lang="ts">
/**
 * 认证与引导阶段通用的工程化简洁布局外壳。
 */

import {useI18n} from 'vue-i18n';
import BrandMark from '@/components/common/BrandMark.vue';
import ToolbarControls from '@/components/common/ToolbarControls.vue';

interface AuthLayoutProps {
  /** 中心内容区最大宽度规格：sm 适用于登录卡片，md 适用于向导配置表单。 */
  size?: 'sm' | 'md';
}

const props = withDefaults(defineProps<AuthLayoutProps>(), {
  size: 'sm',
});

const {t} = useI18n();
</script>

<template>
  <div class="auth-layout">
    <header class="auth-layout__header">
      <BrandMark :subtitle="t('brand.tagline')" />
      <ToolbarControls />
    </header>

    <main class="auth-layout__main">
      <div :class="['auth-layout__stage', `auth-layout__stage--${props.size}`]">
        <slot />
      </div>
    </main>
  </div>
</template>

<style scoped>
.auth-layout {
  position: relative;
  min-height: 100svh;
  display: flex;
  flex-direction: column;
  background-color: var(--fl-bg-canvas);
  color: var(--fl-fg-primary);
  overflow-x: hidden;
  transition:
    background-color var(--fl-transition-base),
    color var(--fl-transition-base);
}

.auth-layout__header {
  width: 100%;
  max-width: 70rem;
  margin: 0 auto;
  padding: var(--fl-space-4) var(--fl-space-6);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-4);
}

.auth-layout__main {
  flex: 1 1 auto;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--fl-space-6) var(--fl-space-6) var(--fl-space-10);
}

.auth-layout__stage {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.auth-layout__stage--sm {
  max-width: 25rem;
}

.auth-layout__stage--md {
  max-width: 33.75rem;
}

@media (max-width: 480px) {
  .auth-layout__header {
    padding: var(--fl-space-4);
  }

  .auth-layout__main {
    padding: var(--fl-space-4) var(--fl-space-4) var(--fl-space-8);
  }
}
</style>
