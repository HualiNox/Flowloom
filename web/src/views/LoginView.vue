<script setup lang="ts">
/**
 * 登录路由视图：负责协调管理员登录请求；
 * 当实例处于未初始化阶段时自动跳转至引导配置视图，否则展示当前会话状态。
 */

import {LogOut, RefreshCw} from '@lucide/vue';
import {ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import type {LoginRequest} from '@/api/auth/types';
import {ApiRequestError} from '@/api/common/httpClient';
import InitialSetupHint from '@/components/auth/InitialSetupHint.vue';
import LoginForm from '@/components/auth/LoginForm.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import AuthLayout from '@/layouts/AuthLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {
  bootstrapStatus,
  isAuthenticated,
  isInitialized,
  signIn,
  signOut,
  refreshStatus,
  clearLocalSession,
} = useAuthSession();

const submitting = ref<boolean>(false);
const refreshing = ref<boolean>(false);
const loggingOut = ref<boolean>(false);
const errorMessage = ref<string | null>(null);

function clearError(): void {
  errorMessage.value = null;
}

/**
 * 将请求异常映射为用户可读的错误文案：
 * 网络异常优先使用本地离线提示；服务端业务错误优先透传 Core 国际化消息。
 */
function resolveErrorMessage(error: unknown): string {
  if (!(error instanceof ApiRequestError)) {
    return t('login.unknownError');
  }
  if (error.isNetworkError) {
    return t('login.networkError');
  }
  if (error.code === AUTH_ERROR_CODE.INVALID_CREDENTIALS) {
    return error.message || t('login.invalidCredentials');
  }
  return error.message || t('login.unknownError');
}

/** 提交管理员凭据并拉取当前实例引导状态；未初始化时自动进入引导向导。 */
async function handleLoginSubmit(credentials: LoginRequest): Promise<void> {
  if (submitting.value) {
    return;
  }

  submitting.value = true;
  errorMessage.value = null;

  try {
    await signIn(credentials);
    if (!isInitialized.value) {
      await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
    }
  } catch (error) {
    errorMessage.value = resolveErrorMessage(error);
  } finally {
    submitting.value = false;
  }
}

/** 重新查询引导状态快照；若会话已失效（401）则回退到未登录态。 */
async function handleRefreshStatus(): Promise<void> {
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
      return;
    }
    errorMessage.value = resolveErrorMessage(error);
  } finally {
    refreshing.value = false;
  }
}

/** 主动退出登录并清理当前管理员会话。 */
async function handleLogout(): Promise<void> {
  loggingOut.value = true;
  errorMessage.value = null;

  try {
    await signOut();
  } catch (error) {
    errorMessage.value = resolveErrorMessage(error);
  } finally {
    loggingOut.value = false;
  }
}
</script>

<template>
  <AuthLayout>
    <Transition name="fl-fade-slide" mode="out-in">
      <div
        v-if="!isAuthenticated"
        key="unauthenticated"
        class="login-view__stack"
      >
        <FlCard>
          <template #header>
            <div class="login-view__heading">
              <h1 class="login-view__title">{{ t('login.title') }}</h1>
              <p class="login-view__subtitle">{{ t('login.subtitle') }}</p>
            </div>
          </template>

          <LoginForm
            :loading="submitting"
            :error-message="errorMessage"
            @submit="handleLoginSubmit"
            @clear-error="clearError"
          />
        </FlCard>

        <InitialSetupHint />
      </div>

      <FlCard v-else key="authenticated">
        <template #header>
          <div class="login-view__session-header">
            <FlBadge variant="solid">{{
              t('session.authenticatedBadge')
            }}</FlBadge>
            <h1 class="login-view__title">
              {{ t('session.authenticatedTitle') }}
            </h1>
            <p class="login-view__subtitle">
              {{ t('session.authenticatedSubtitle') }}
            </p>
          </div>
        </template>

        <div class="login-view__session-body">
          <Transition name="fl-fade-slide">
            <FlAlert v-if="errorMessage" variant="error">
              {{ errorMessage }}
            </FlAlert>
          </Transition>

          <dl v-if="bootstrapStatus" class="login-view__session-grid">
            <div class="login-view__session-item">
              <dt>{{ t('session.instanceIdLabel') }}</dt>
              <dd>
                <code>{{ bootstrapStatus.instanceId }}</code>
              </dd>
            </div>
            <div
              v-if="bootstrapStatus.instanceUrl"
              class="login-view__session-item"
            >
              <dt>{{ t('session.instanceUrlLabel') }}</dt>
              <dd>
                <code>{{ bootstrapStatus.instanceUrl }}</code>
              </dd>
            </div>
            <div class="login-view__session-item">
              <dt>{{ t('session.phaseLabel') }}</dt>
              <dd>
                <code>{{ bootstrapStatus.phase }}</code>
              </dd>
            </div>
          </dl>
        </div>

        <template #footer>
          <div class="login-view__session-actions">
            <FlButton
              variant="secondary"
              :loading="refreshing"
              :disabled="loggingOut"
              @click="handleRefreshStatus"
            >
              <RefreshCw v-if="!refreshing" :size="15" aria-hidden="true" />
              <span>{{ t('session.refresh') }}</span>
            </FlButton>

            <FlButton
              variant="primary"
              :loading="loggingOut"
              :disabled="refreshing"
              @click="handleLogout"
            >
              <LogOut v-if="!loggingOut" :size="15" aria-hidden="true" />
              <span>
                {{ loggingOut ? t('session.loggingOut') : t('session.logout') }}
              </span>
            </FlButton>
          </div>
        </template>
      </FlCard>
    </Transition>
  </AuthLayout>
</template>

<style scoped>
.login-view__stack {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.login-view__heading,
.login-view__session-header {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.login-view__session-header {
  align-items: flex-start;
  gap: var(--fl-space-3);
}

.login-view__title {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.login-view__subtitle {
  font-size: 13.5px;
  line-height: 1.5;
  color: var(--fl-fg-secondary);
}

.login-view__session-body {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.login-view__session-grid {
  margin: 0;
  display: grid;
  grid-template-columns: 1fr;
  gap: var(--fl-space-3);
  padding: var(--fl-space-4);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.login-view__session-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  font-size: 13px;
}

.login-view__session-item dt {
  color: var(--fl-fg-muted);
}

.login-view__session-item dd {
  margin: 0;
  font-weight: 500;
  color: var(--fl-fg-primary);
  text-align: right;
  word-break: break-all;
}

.login-view__session-item code {
  padding: 2px 6px;
  border-radius: 4px;
  background-color: var(--fl-bg-muted);
  font-size: 12px;
}

.login-view__session-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
}
</style>
