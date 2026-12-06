<script setup lang="ts">
/**
 * 控制台系统设置路由视图。
 * 提供管理员账号重置（用户名与密码变更），成功后清除本地会话并引导重新登录。
 */

import {RefreshCw, User} from '@lucide/vue';
import {onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {getAdminAccount, resetAdminAccount} from '@/api/auth/authApi';
import {AUTH_ERROR_CODE, USER_ERROR_CODE} from '@/api/auth/errorCodes';
import type {ResetAdminAccountRequest} from '@/api/auth/types';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import AccountResetForm from '@/components/auth/AccountResetForm.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {refreshStatus, clearLocalSession, setLoginNotice} = useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();

const loadingAccount = ref<boolean>(false);
const currentUsername = ref<string>('');
const loadError = ref<string | null>(null);

const submitting = ref<boolean>(false);
const submitError = ref<string | null>(null);

let fetchAbortController: AbortController | null = null;

function abortFetch(): void {
  if (fetchAbortController) {
    fetchAbortController.abort();
    fetchAbortController = null;
  }
}

function clearSubmitError(): void {
  submitError.value = null;
}

function resolveUserResetError(error: unknown): string {
  if (!(error instanceof ApiRequestError)) {
    return t('settings.account.submitError');
  }
  if (error.isNetworkError) {
    return t('settings.networkError');
  }
  switch (error.code) {
    case USER_ERROR_CODE.INVALID_USERNAME_LENGTH:
      return (
        error.message || t('settings.account.errors.INVALID_USERNAME_LENGTH')
      );
    case USER_ERROR_CODE.INVALID_USERNAME_CHARACTERS:
      return (
        error.message ||
        t('settings.account.errors.INVALID_USERNAME_CHARACTERS')
      );
    case USER_ERROR_CODE.INVALID_PASSWORD_LENGTH:
      return (
        error.message || t('settings.account.errors.INVALID_PASSWORD_LENGTH')
      );
    case USER_ERROR_CODE.PASSWORDS_DO_NOT_MATCH:
      return (
        error.message || t('settings.account.errors.PASSWORDS_DO_NOT_MATCH')
      );
    case USER_ERROR_CODE.INVALID_OLD_PASSWORD:
      return error.message || t('settings.account.errors.INVALID_OLD_PASSWORD');
    case USER_ERROR_CODE.PASSWORD_UNCHANGED:
      return error.message || t('settings.account.errors.PASSWORD_UNCHANGED');
    default:
      return error.message || t('settings.account.submitError');
  }
}

/** 处理 401 会话失效或 403 实例未初始化跳转。 */
async function handleAuthOrBootstrapRedirect(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    abortFetch();
    clearLocalSession();
    await router.replace({name: ROUTE_NAMES.LOGIN});
    return true;
  }
  if (
    error.status === 403 &&
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
  ) {
    abortFetch();
    try {
      await refreshStatus();
      await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
    } catch {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
    }
    return true;
  }
  return false;
}

/** 加载当前管理员用户名用于卡片展示与表单预填。 */
async function loadAccount(): Promise<void> {
  if (loadingAccount.value) {
    return;
  }

  abortFetch();
  const controller = new AbortController();
  fetchAbortController = controller;
  loadingAccount.value = true;
  loadError.value = null;

  try {
    const account = await getAdminAccount(controller.signal);
    if (controller.signal.aborted) {
      return;
    }
    currentUsername.value = account.username;
  } catch (error) {
    if (controller.signal.aborted) {
      return;
    }
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    loadError.value =
      error instanceof ApiRequestError && error.isNetworkError
        ? t('settings.networkError')
        : t('settings.account.loadError');
  } finally {
    if (fetchAbortController === controller) {
      fetchAbortController = null;
    }
    loadingAccount.value = false;
  }
}

/** 提交管理员账号重置；成功后清除本地会话并跳转登录页。 */
async function handleResetSubmit(
  payload: ResetAdminAccountRequest,
): Promise<void> {
  if (submitting.value) {
    return;
  }

  submitting.value = true;
  submitError.value = null;

  try {
    await resetAdminAccount(payload);
    clearLocalSession();
    setLoginNotice('accountReset');
    await router.replace({name: ROUTE_NAMES.LOGIN});
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    submitError.value = resolveUserResetError(error);
  } finally {
    submitting.value = false;
  }
}

onMounted(() => {
  void loadAccount();
});

onUnmounted(() => {
  abortFetch();
});
</script>

<template>
  <div class="settings-view">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="secondary"
        size="sm"
        :loading="loadingAccount"
        :disabled="submitting || loggingOut"
        @click="loadAccount"
      >
        <RefreshCw v-if="!loadingAccount" :size="14" aria-hidden="true" />
        <span>{{ t('settings.refreshAction') }}</span>
      </FlButton>
    </Teleport>

    <header class="settings-view__header">
      <h1 class="settings-view__title">
        {{ t('settings.title') }}
      </h1>

      <FlBadge v-if="currentUsername" variant="outline">
        <User :size="12" aria-hidden="true" />
        <span>
          {{
            t('settings.account.currentUserLabel', {
              username: currentUsername,
            })
          }}
        </span>
      </FlBadge>
      <FlBadge v-else-if="loadingAccount" variant="muted">
        <span>{{ t('settings.account.loadingAccount') }}</span>
      </FlBadge>
    </header>

    <Transition name="fl-fade-slide">
      <FlAlert v-if="loadError" variant="error">
        {{ loadError }}
      </FlAlert>
    </Transition>

    <FlCard padding="lg" :elevated="false">
      <template #header>
        <div class="settings-card__header">
          <div class="settings-card__heading">
            <h2 class="settings-card__title">
              {{ t('settings.account.title') }}
            </h2>
            <p class="settings-card__subtitle">
              {{ t('settings.account.subtitle') }}
            </p>
          </div>

          <FlBadge v-if="currentUsername" variant="muted">
            <code>{{ currentUsername }}</code>
          </FlBadge>
        </div>
      </template>

      <AccountResetForm
        :initial-username="currentUsername"
        :loading="submitting"
        :error-message="submitError"
        @submit="handleResetSubmit"
        @clear-error="clearSubmitError"
      />
    </FlCard>
  </div>
</template>

<style scoped>
.settings-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-6);
}

.settings-view__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-4);
  flex-wrap: wrap;
}

.settings-view__title {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.settings-card__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--fl-space-4);
  flex-wrap: wrap;
}

.settings-card__heading {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.settings-card__title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.settings-card__subtitle {
  font-size: 13px;
  line-height: 1.55;
  color: var(--fl-fg-secondary);
  max-width: 600px;
}
</style>
