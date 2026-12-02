<script setup lang="ts">
/**
 * 控制台空面板主视图。
 * 承接管理员登录并完成实例引导后的工作台入口：
 * 目前保持简洁的空面板画布，同时提供实时的 Core 状态刷新与会话元数据展示。
 */

import {Cpu, Laptop, LayoutGrid, RefreshCw, Workflow} from '@lucide/vue';
import {ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import ConsoleLayout from '@/layouts/ConsoleLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {
  bootstrapStatus,
  isInitialized,
  refreshStatus,
  signOut,
  clearLocalSession,
} = useAuthSession();

const refreshing = ref<boolean>(false);
const loggingOut = ref<boolean>(false);
const errorMessage = ref<string | null>(null);

function resolveErrorMessage(error: unknown): string {
  if (!(error instanceof ApiRequestError)) {
    return t('dashboard.overview.refreshError');
  }
  if (error.isNetworkError) {
    return t('login.networkError');
  }
  return error.message || t('dashboard.overview.refreshError');
}

/** 重新同步实例运行状态；若会话失效则退回登录页，若回退至升级阶段则跳转引导页。 */
async function handleRefreshStatus(): Promise<void> {
  if (refreshing.value) {
    return;
  }

  refreshing.value = true;
  errorMessage.value = null;

  try {
    await refreshStatus();
    if (!isInitialized.value) {
      await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
    }
  } catch (error) {
    if (
      error instanceof ApiRequestError &&
      (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED)
    ) {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
      return;
    }
    errorMessage.value = resolveErrorMessage(error);
  } finally {
    refreshing.value = false;
  }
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
</script>

<template>
  <ConsoleLayout
    :title="t('dashboard.nav.overview')"
    active-nav="overview"
    :instance-id="bootstrapStatus?.instanceId"
    :instance-url="bootstrapStatus?.instanceUrl"
    :logging-out="loggingOut"
    @logout="handleLogout"
  >
    <template #headerActions>
      <FlButton
        variant="secondary"
        size="sm"
        :loading="refreshing"
        :disabled="loggingOut"
        @click="handleRefreshStatus"
      >
        <RefreshCw v-if="!refreshing" :size="14" aria-hidden="true" />
        <span>{{ t('session.refresh') }}</span>
      </FlButton>
    </template>

    <div class="dashboard-view">
      <header class="dashboard-view__header">
        <div class="dashboard-view__heading">
          <h1 class="dashboard-view__title">
            {{ t('dashboard.overview.title') }}
          </h1>
          <p class="dashboard-view__subtitle">
            {{ t('dashboard.overview.subtitle') }}
          </p>
        </div>

        <FlBadge v-if="bootstrapStatus" variant="outline">
          <span class="dashboard-view__badge-dot" aria-hidden="true" />
          <code>{{ bootstrapStatus.phase }}</code>
        </FlBadge>
      </header>

      <Transition name="fl-fade-slide">
        <FlAlert v-if="errorMessage" variant="error">
          {{ errorMessage }}
        </FlAlert>
      </Transition>

      <section class="dashboard-empty">
        <div class="dashboard-empty__emblem" aria-hidden="true">
          <LayoutGrid :size="20" />
        </div>
        <h2 class="dashboard-empty__title">
          {{ t('dashboard.empty.title') }}
        </h2>
        <p class="dashboard-empty__description">
          {{ t('dashboard.empty.description') }}
        </p>

        <div class="dashboard-empty__modules">
          <span class="dashboard-empty__chip">
            <Laptop :size="13" aria-hidden="true" />
            <span>{{ t('dashboard.empty.modules.devices') }}</span>
          </span>
          <span class="dashboard-empty__chip">
            <Workflow :size="13" aria-hidden="true" />
            <span>{{ t('dashboard.empty.modules.workflows') }}</span>
          </span>
          <span class="dashboard-empty__chip">
            <Cpu :size="13" aria-hidden="true" />
            <span>{{ t('dashboard.empty.modules.skills') }}</span>
          </span>
        </div>
      </section>

      <FlCard v-if="bootstrapStatus" padding="md" :elevated="false">
        <div class="dashboard-instance">
          <span class="dashboard-instance__title">
            {{ t('dashboard.instanceCard.title') }}
          </span>
          <dl class="dashboard-instance__meta">
            <div class="dashboard-instance__item">
              <dt>{{ t('session.instanceIdLabel') }}</dt>
              <dd>
                <code>{{ bootstrapStatus.instanceId }}</code>
              </dd>
            </div>
            <div
              v-if="bootstrapStatus.instanceUrl"
              class="dashboard-instance__item"
            >
              <dt>{{ t('session.instanceUrlLabel') }}</dt>
              <dd>
                <code>{{ bootstrapStatus.instanceUrl }}</code>
              </dd>
            </div>
            <div class="dashboard-instance__item">
              <dt>{{ t('session.phaseLabel') }}</dt>
              <dd>
                <code>{{ bootstrapStatus.phase }}</code>
              </dd>
            </div>
          </dl>
        </div>
      </FlCard>
    </div>
  </ConsoleLayout>
</template>

<style scoped>
.dashboard-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-6);
}

.dashboard-view__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--fl-space-4);
  flex-wrap: wrap;
}

.dashboard-view__heading {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.dashboard-view__title {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.dashboard-view__subtitle {
  font-size: 13.5px;
  color: var(--fl-fg-secondary);
}

.dashboard-view__badge-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-fg-primary);
}

.dashboard-empty {
  min-height: 360px;
  padding: var(--fl-space-10) var(--fl-space-6);
  border-radius: var(--fl-radius-lg);
  border: 1px dashed var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
}

.dashboard-empty__emblem {
  width: 44px;
  height: 44px;
  margin-bottom: var(--fl-space-4);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.dashboard-empty__title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.dashboard-empty__description {
  margin-top: var(--fl-space-2);
  max-width: 440px;
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--fl-fg-secondary);
}

.dashboard-empty__modules {
  margin-top: var(--fl-space-6);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.dashboard-empty__chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 var(--fl-space-3);
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-size: 12px;
  color: var(--fl-fg-muted);
}

.dashboard-instance {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
}

.dashboard-instance__title {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.dashboard-instance__meta {
  margin: 0;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: var(--fl-space-4);
}

.dashboard-instance__item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.dashboard-instance__item dt {
  font-size: 12px;
  color: var(--fl-fg-muted);
}

.dashboard-instance__item dd {
  margin: 0;
  word-break: break-all;
}

.dashboard-instance__item code {
  padding: 2px 6px;
  border-radius: 4px;
  background-color: var(--fl-bg-muted);
  font-size: 12px;
  color: var(--fl-fg-primary);
}
</style>
