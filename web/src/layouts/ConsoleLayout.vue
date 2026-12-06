<script setup lang="ts">
/**
 * 控制台主工作台持久化黑白极简外壳布局。
 * 作为控制台嵌套路由的父级布局常驻挂载：在页面切换时保持左侧导航栏、顶部工具栏与网格画布稳定不重绘，
 * 仅在主舞台区按路由渲染对应子视图，并通过控制台上下文接收子页面投送的顶部操作与动态标题。
 */

import {
  Cpu,
  Laptop,
  LayoutGrid,
  LogOut,
  Menu,
  SlidersHorizontal,
  User,
  Workflow,
  X,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRoute, useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import FlButton from '@/components/base/FlButton.vue';
import BrandMark from '@/components/common/BrandMark.vue';
import ToolbarControls from '@/components/common/ToolbarControls.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {
  provideConsoleShell,
  type ConsoleNavKey,
} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const route = useRoute();
const router = useRouter();
const {
  adminUsername,
  adminAvatarUrl,
  loadAdminAccount,
  refreshStatus,
  signOut,
  clearLocalSession,
} = useAuthSession();

const mobileNavOpen = ref<boolean>(false);
const loggingOut = ref<boolean>(false);
const titleOverride = ref<string | null>(null);
const topbarActionsRef = ref<HTMLElement | null>(null);
const avatarLoadError = ref<boolean>(false);

const activeNav = computed<ConsoleNavKey>(
  () => route.meta.activeNav ?? 'overview',
);

const isFullWidthStage = computed<boolean>(() => Boolean(route.meta.fullWidth));

const resolvedTitle = computed<string>(() => {
  if (titleOverride.value) {
    return titleOverride.value;
  }
  return route.meta.titleKey ? t(route.meta.titleKey) : '';
});

function setPageTitle(title: string | null): void {
  titleOverride.value = title;
}

provideConsoleShell({
  topbarActionsTarget: topbarActionsRef,
  loggingOut,
  setPageTitle,
});

watch(
  () => route.name,
  (name) => {
    closeMobileNav();
    if (name !== ROUTE_NAMES.DEVICE_DETAIL) {
      titleOverride.value = null;
    }
  },
);

watch(adminAvatarUrl, () => {
  avatarLoadError.value = false;
});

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
    routeName: ROUTE_NAMES.WORKFLOWS,
    enabled: true,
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
    routeName: ROUTE_NAMES.SETTINGS,
    enabled: true,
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
  if (route.name === routeName) {
    return;
  }
  await router.push({name: routeName});
}

/** 退出管理员会话并返回登录页。 */
async function handleLogout(): Promise<void> {
  if (loggingOut.value) {
    return;
  }

  loggingOut.value = true;

  try {
    await signOut();
  } finally {
    loggingOut.value = false;
    await router.replace({name: ROUTE_NAMES.LOGIN});
  }
}

/** 挂载外壳时加载当前登录管理员用户名与头像状态用于左下角账号卡片展示。 */
async function syncSidebarAccount(): Promise<void> {
  try {
    await loadAdminAccount();
  } catch (error) {
    if (!(error instanceof ApiRequestError)) {
      return;
    }
    if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
      return;
    }
    if (
      error.status === 403 &&
      error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
    ) {
      try {
        await refreshStatus();
        await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
      } catch {
        clearLocalSession();
        await router.replace({name: ROUTE_NAMES.LOGIN});
      }
    }
  }
}

function handleKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && mobileNavOpen.value) {
    closeMobileNav();
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleKeydown);
  void syncSidebarAccount();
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
                item.enabled && activeNav === item.key ? 'page' : undefined
              "
              :class="[
                'console-layout__nav-item',
                {
                  'console-layout__nav-item--active':
                    item.enabled && activeNav === item.key,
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
        <button
          v-if="adminUsername"
          type="button"
          class="console-layout__account-box"
          :title="t('dashboard.nav.settings')"
          @click="handleNavSelect(ROUTE_NAMES.SETTINGS)"
        >
          <span class="console-layout__account-avatar" aria-hidden="true">
            <img
              v-if="adminAvatarUrl && !avatarLoadError"
              :src="adminAvatarUrl"
              :alt="adminUsername"
              class="console-layout__account-avatar-img"
              @error="avatarLoadError = true"
            />
            <User v-else :size="15" />
          </span>
          <div class="console-layout__account-meta">
            <span class="console-layout__account-name" :title="adminUsername">
              {{ adminUsername }}
            </span>
            <span class="console-layout__account-role">
              {{ t('session.adminRole') }}
            </span>
          </div>
        </button>

        <FlButton
          variant="ghost"
          size="sm"
          block
          :loading="loggingOut"
          @click="handleLogout"
        >
          <LogOut v-if="!loggingOut" :size="14" aria-hidden="true" />
          <span>
            {{ loggingOut ? t('session.loggingOut') : t('session.logout') }}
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
          <span class="console-layout__topbar-title">{{ resolvedTitle }}</span>
        </div>

        <div class="console-layout__topbar-right">
          <div ref="topbarActionsRef" class="console-layout__topbar-actions" />
          <ToolbarControls />
        </div>
      </header>

      <main
        :class="[
          'console-layout__main',
          {'console-layout__main--full': isFullWidthStage},
        ]"
      >
        <div
          v-if="!isFullWidthStage"
          class="console-layout__grid"
          aria-hidden="true"
        />
        <div
          :class="[
            'console-layout__stage',
            {'console-layout__stage--full': isFullWidthStage},
          ]"
        >
          <RouterView v-slot="{Component}">
            <Transition name="fl-stage">
              <component :is="Component" />
            </Transition>
          </RouterView>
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

.console-layout__account-box {
  width: 100%;
  padding: var(--fl-space-2) var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  text-align: left;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.console-layout__account-box:hover {
  background-color: var(--fl-bg-hover);
  border-color: var(--fl-border-default);
}

.console-layout__account-avatar {
  width: 30px;
  height: 30px;
  flex-shrink: 0;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}

.console-layout__account-avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.console-layout__account-meta {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.console-layout__account-name {
  font-size: 13px;
  font-weight: 500;
  line-height: 1.35;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.console-layout__account-role {
  font-size: 11.5px;
  line-height: 1.3;
  color: var(--fl-fg-muted);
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

.console-layout__topbar-actions {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
}

.console-layout__topbar-actions:empty {
  display: none;
}

.console-layout__main {
  position: relative;
  flex: 1 1 auto;
  padding: var(--fl-space-8) var(--fl-space-6) var(--fl-space-10);
}

.console-layout__main--full {
  padding: 0;
  display: flex;
  flex-direction: column;
  min-height: 0;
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

.console-layout__stage--full {
  max-width: none;
  margin: 0;
  flex: 1 1 auto;
  min-height: 0;
  gap: 0;
}

@media (min-width: 1025px) {
  .console-layout__main--full {
    height: calc(100svh - 60px);
    overflow: hidden;
  }

  .console-layout__stage--full {
    height: 100%;
  }
}

/* 仅保留克制的入场微过渡，避免 leave 阶段留白导致闪白 */
.fl-stage-enter-active {
  transition:
    opacity 140ms cubic-bezier(0.2, 0, 0, 1),
    transform 140ms cubic-bezier(0.2, 0, 0, 1);
}

.fl-stage-enter-from {
  opacity: 0.45;
  transform: translateY(4px);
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

  .console-layout__main:not(.console-layout__main--full) {
    padding: var(--fl-space-6) var(--fl-space-4) var(--fl-space-8);
  }
}
</style>
