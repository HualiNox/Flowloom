<script setup lang="ts">
/**
 * 顶部工具栏控件，提供中英文切换与黑白主题极性切换。
 */

import {Languages, Moon, Sun} from '@lucide/vue';
import {useI18n} from 'vue-i18n';
import FlButton from '@/components/base/FlButton.vue';
import {useTheme} from '@/composables/useTheme';
import {SUPPORTED_LOCALES, toggleAppLocale} from '@/i18n';

const {locale, t} = useI18n();
const {isDark, toggleTheme} = useTheme();
</script>

<template>
  <div class="toolbar-controls">
    <FlButton
      variant="ghost"
      size="sm"
      :aria-label="t('controls.switchLanguage')"
      :title="t('controls.switchLanguage')"
      @click="toggleAppLocale"
    >
      <Languages :size="15" aria-hidden="true" />
      <span class="toolbar-controls__code">
        {{ locale === SUPPORTED_LOCALES.ZH_CN ? 'EN' : '中文' }}
      </span>
    </FlButton>

    <FlButton
      variant="ghost"
      size="sm"
      :aria-label="
        isDark ? t('controls.switchToLight') : t('controls.switchToDark')
      "
      :title="isDark ? t('controls.switchToLight') : t('controls.switchToDark')"
      @click="toggleTheme"
    >
      <Sun v-if="isDark" :size="15" aria-hidden="true" />
      <Moon v-else :size="15" aria-hidden="true" />
    </FlButton>
  </div>
</template>

<style scoped>
.toolbar-controls {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-1);
}

.toolbar-controls__code {
  font-size: 0.75rem;
  font-weight: 500;
  letter-spacing: 0.02em;
}
</style>
