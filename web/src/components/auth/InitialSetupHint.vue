<script setup lang="ts">
/**
 * 可折叠的首次启动引导提示组件。
 * 提示用户 Flowloom Core 首次启动时写入初始管理员密码的文件位置。
 */

import {ChevronDown, Terminal} from '@lucide/vue';
import {ref} from 'vue';
import {useI18n} from 'vue-i18n';
import FlCollapse from '@/components/base/FlCollapse.vue';

const {t} = useI18n();
const expanded = ref<boolean>(false);

function toggleExpanded(): void {
  expanded.value = !expanded.value;
}
</script>

<template>
  <div class="setup-hint">
    <button
      type="button"
      class="setup-hint__trigger"
      :aria-expanded="expanded"
      @click="toggleExpanded"
    >
      <span class="setup-hint__trigger-label">
        <Terminal :size="14" aria-hidden="true" />
        <span>{{ t('setupHint.trigger') }}</span>
      </span>
      <ChevronDown
        :size="15"
        :class="[
          'setup-hint__chevron',
          {'setup-hint__chevron--open': expanded},
        ]"
        aria-hidden="true"
      />
    </button>

    <FlCollapse :expanded="expanded">
      <div class="setup-hint__panel">
        <p class="setup-hint__summary">{{ t('setupHint.summary') }}</p>

        <dl class="setup-hint__meta">
          <div class="setup-hint__row">
            <dt>{{ t('setupHint.usernameLabel') }}</dt>
            <dd><code>admin</code></dd>
          </div>
          <div class="setup-hint__row">
            <dt>{{ t('setupHint.passwordPathLabel') }}</dt>
            <dd>
              <code>{{ t('setupHint.passwordPathValue') }}</code>
            </dd>
          </div>
        </dl>

        <p class="setup-hint__note">{{ t('setupHint.note') }}</p>
      </div>
    </FlCollapse>
  </div>
</template>

<style scoped>
.setup-hint {
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.setup-hint__trigger {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
  padding: var(--fl-space-3) var(--fl-space-4);
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
  cursor: pointer;
  border-radius: var(--fl-radius-md);
  transition: color var(--fl-transition-fast);
}

.setup-hint__trigger:hover {
  color: var(--fl-fg-primary);
}

.setup-hint__trigger-label {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
}

.setup-hint__chevron {
  transition: transform var(--fl-transition-base);
}

.setup-hint__chevron--open {
  transform: rotate(180deg);
}

.setup-hint__panel {
  padding: 0 var(--fl-space-4) var(--fl-space-4);
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
  font-size: 0.75rem;
  line-height: 1.55;
  color: var(--fl-fg-secondary);
}

.setup-hint__meta {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--fl-space-3);
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
}

.setup-hint__row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.setup-hint__row dt {
  color: var(--fl-fg-muted);
}

.setup-hint__row dd {
  margin: 0;
}

.setup-hint__row code {
  padding: 2px 6px;
  border-radius: 4px;
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-primary);
  font-size: 0.71875rem;
}

.setup-hint__note {
  color: var(--fl-fg-muted);
}
</style>
