<script setup lang="ts">
/**
 * 控制台主工作台通用黑白极简外壳布局。
 * 提供左侧模块导航栏（含移动端抽屉适配）、顶部工具栏、实例连接摘要与主工作区画布。
 */

import {
  Cpu,
  Laptop,
  LayoutGrid,
  LogOut,
  Menu,
  SlidersHorizontal,
  Workflow,
  X,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import FlButton from '@/components/base/FlButton.vue';
import BrandMark from '@/components/common/BrandMark.vue';
import ToolbarControls from '@/components/common/ToolbarControls.vue';
import {ROUTE_NAMES} from '@/router/routes';

export type ConsoleNavKey =
  'overview' | 'devices' | 'workflows' | 'skills' | 'settings';

interface ConsoleLayoutProps {
  /** 顶部栏展示的当前页面标题。 */
  title: string;
  /** 当前激活的侧边栏导航项标识。 */
  activeNav?: ConsoleNavKey;
  /** 当前已连接 Core 的实例 ID。 */
  instanceId?: string;
  /** 当前实例配置的外网访问 URL（如有）。 */
  instanceUrl?: string | null;
  /** 是否处于退出登录提交中。 */
  loggingOut?: boolean;
}

const props = withDefaults(defineProps<ConsoleLayoutProps>(), {
  activeNav: 'overview',
  instanceId: undefined,
  instanceUrl: null,
  loggingOut: false,
});

const emit = defineEmits<{
  /** 用户点击侧边栏退出登录时派发。 */
  logout: [];
}>();

const {t} = useI18n();
const router = useRouter();
const mobileNavOpen = ref<boolean>(false);

const navItems = computed(() => [
  {
    key: 'overview' as const,
    label: t('dashboard.nav.overview'),
    icon: LayoutGrid,
    routeName: ROUTE_NAMES.DASHBOARD,
    enabled: true,
  },
  {
    key: 'devices' as const,
    label: t('dashboard.nav.devices'),
    icon: Laptop,
    routeName: ROUTE_NAMES.DEVICES,
    enabled: true,
  },
  {
    key: 'workflows' as const,
    label: t('dashboard.nav.workflows'),
    icon: Workflow,
    routeName: null,
    enabled: false,
  },
  {
    key: 'skills' as const,
    label: t('dashboard.nav.skills'),
    icon: Cpu,
    routeName: null,
    enabled: false,
  },
  {
    key: 'settings' as const,
    label: t('dashboard.nav.settings'),
    icon: SlidersHorizontal,
    routeName: null,
    enabled: false,
  },
]);

function closeMobileNav(): void {
  mobileNavOpen.value = false;
}

async function handleNavSelect(routeName: string | null): Promise<void> {
  if (!routeName) {
    return;
  }
  closeMobileNav();
  await router.push({name: routeName});
}

function handleKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && mobileNavOpen.value) {
    closeMobileNav();
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleKeydown);
});

onUnmounted(() => {
  window.removeEventListener('keydown', handleKeydown);
});
</script>

<template>
  <div class="console-layout">
    <Transition name="fl-fade">
      <div
        v-if="mobileNavOpen"
        class="console-layout__backdrop"
        aria-hidden="true"
        @click="closeMobileNav"
      />
    </Transition>

    <aside
      :class="[
        'console-layout__sidebar',
        {'console-layout__sidebar--open': mobileNavOpen},
      ]"
    >
      <div class="console-layout__sidebar-header">
        <BrandMark />
        <FlButton
          class="console-layout__close-btn"
          variant="ghost"
          size="sm"
          :aria-label="t('dashboard.closeNav')"
          @click="closeMobileNav"
        >
          <X :size="16" aria-hidden="true" />
        </FlButton>
      </div>

      <nav
        class="console-layout__nav"
        :aria-label="t('dashboard.navSectionLabel')"
      >
        <ul class="console-layout__nav-list">
          <li v-for="item in navItems" :key="item.key">
            <button
              type="button"
              :disabled="!item.enabled"
              :aria-current="
                item.enabled && props.activeNav === item.key
                  ? 'page'
                  : undefined
              "
              :class="[
                'console-layout__nav-item',
                {
                  'console-layout__nav-item--active':
                    item.enabled && props.activeNav === item.key,
                  'console-layout__nav-item--disabled': !item.enabled,
                },
              ]"
              @click="handleNavSelect(item.routeName)"
            >
              <span class="console-layout__nav-leading">
                <component :is="item.icon" :size="16" aria-hidden="true" />
                <span>{{ item.label }}</span>
              </span>
              <span v-if="!item.enabled" class="console-layout__soon-tag">
                {{ t('dashboard.soonTag') }}
              </span>
            </button>
          </li>
        </ul>
      </nav>

      <div class="console-layout__sidebar-footer">
        <div v-if="props.instanceId" class="console-layout__instance-box">
          <div class="console-layout__instance-status">
            <span class="console-layout__status-dot" aria-hidden="true" />
            <span>{{ t('session.authenticatedBadge') }}</span>
          </div>
          <code class="console-layout__instance-id" :title="props.instanceId">
            {{ props.instanceId }}
          </code>
          <span
            v-if="props.instanceUrl"
            class="console-layout__instance-url"
            :title="props.instanceUrl"
          >
            {{ props.instanceUrl }}
          </span>
        </div>

        <FlButton
          variant="ghost"
          size="sm"
          block
          :loading="props.loggingOut"
          @click="emit('logout')"
        >
          <LogOut v-if="!props.loggingOut" :size="14" aria-hidden="true" />
          <span>
            {{
              props.loggingOut ? t('session.loggingOut') : t('session.logout')
            }}
          </span>
        </FlButton>
      </div>
    </aside>

    <div class="console-layout__content">
      <header class="console-layout__topbar">
        <div class="console-layout__topbar-left">
          <FlButton
            class="console-layout__menu-btn"
            variant="ghost"
            size="sm"
            :aria-label="t('dashboard.openNav')"
            @click="mobileNavOpen = true"
          >
            <Menu :size="17" aria-hidden="true" />
          </FlButton>
          <span class="console-layout__topbar-title">{{ props.title }}</span>
        </div>

        <div class="console-layout__topbar-right">
          <slot name="headerActions" />
          <ToolbarControls />
        </div>
      </header>

      <main class="console-layout__main">
        <div class="console-layout__grid" aria-hidden="true" />
        <div class="console-layout__stage">
          <slot />
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
.console-layout {
  min-height: 100svh;
  display: flex;
  background-color: var(--fl-bg-canvas);
  color: var(--fl-fg-primary);
  transition:
    background-color var(--fl-transition-base),
    color var(--fl-transition-base);
}

.console-layout__backdrop {
  position: fixed;
  inset: 0;
  z-index: 20;
  background-color: rgba(9, 9, 11, 0.45);
  backdrop-filter: blur(2px);
}

.console-layout__sidebar {
  position: sticky;
  top: 0;
  z-index: 30;
  width: 248px;
  height: 100svh;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border-right: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  transition:
    transform var(--fl-transition-base),
    background-color var(--fl-transition-base),
    border-color var(--fl-transition-base);
}

.console-layout__sidebar-header {
  height: 60px;
  padding: 0 var(--fl-space-4);
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--fl-border-subtle);
  flex-shrink: 0;
}

.console-layout__close-btn {
  display: none;
}

.console-layout__nav {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: var(--fl-space-4) var(--fl-space-3);
}

.console-layout__nav-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.console-layout__nav-item {
  width: 100%;
  height: 36px;
  padding: 0 var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid transparent;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
  font-size: 13.5px;
  font-weight: 500;
  color: var(--fl-fg-secondary);
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.console-layout__nav-item:hover:not(:disabled) {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.console-layout__nav-item--active {
  background-color: var(--fl-bg-muted);
  border-color: var(--fl-border-subtle);
  color: var(--fl-fg-primary);
}

.console-layout__nav-item--disabled {
  color: var(--fl-fg-muted);
  opacity: 0.65;
  cursor: not-allowed;
}

.console-layout__nav-leading {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-3);
  min-width: 0;
}

.console-layout__soon-tag {
  font-size: 11px;
  font-weight: 500;
  color: var(--fl-fg-muted);
  padding: 1px 6px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  white-space: nowrap;
}

.console-layout__sidebar-footer {
  padding: var(--fl-space-3);
  border-top: 1px solid var(--fl-border-subtle);
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-2);
}

.console-layout__instance-box {
  padding: var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.console-layout__instance-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.console-layout__status-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-fg-primary);
}

.console-layout__instance-id {
  font-size: 11.5px;
  color: var(--fl-fg-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.console-layout__instance-url {
  font-size: 11.5px;
  color: var(--fl-fg-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.console-layout__content {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.console-layout__topbar {
  position: sticky;
  top: 0;
  z-index: 10;
  height: 60px;
  padding: 0 var(--fl-space-6);
  border-bottom: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-canvas);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-4);
  transition:
    background-color var(--fl-transition-base),
    border-color var(--fl-transition-base);
}

.console-layout__topbar-left {
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  min-width: 0;
}

.console-layout__menu-btn {
  display: none;
}

.console-layout__topbar-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.console-layout__topbar-right {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
  flex-shrink: 0;
}

.console-layout__main {
  position: relative;
  flex: 1 1 auto;
  padding: var(--fl-space-8) var(--fl-space-6) var(--fl-space-10);
}

.console-layout__grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image: radial-gradient(var(--fl-grid-dot) 1px, transparent 1px);
  background-size: 24px 24px;
  mask-image: linear-gradient(to bottom, #000 0%, transparent 85%);
}

.console-layout__stage {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 1080px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-6);
}

@media (max-width: 768px) {
  .console-layout__sidebar {
    position: fixed;
    left: 0;
    top: 0;
    transform: translateX(-100%);
    box-shadow: var(--fl-shadow-card);
  }

  .console-layout__sidebar--open {
    transform: translateX(0);
  }

  .console-layout__close-btn,
  .console-layout__menu-btn {
    display: inline-flex;
  }

  .console-layout__topbar {
    padding: 0 var(--fl-space-4);
  }

  .console-layout__main {
    padding: var(--fl-space-6) var(--fl-space-4) var(--fl-space-8);
  }
}
</style>
