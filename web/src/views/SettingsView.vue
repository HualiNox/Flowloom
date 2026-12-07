<script setup lang="ts">
/**
 * 控制台系统设置路由视图。
 * 提供系统基本信息（实例 ID、访问地址、运行阶段）、管理员头像上传/移除，
 * 以及管理员账号重置（用户名与密码变更，成功后清除本地会话并引导重新登录）。
 */

import {Check, Copy, RefreshCw} from '@lucide/vue';
import {onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {
  deleteAdminAvatar,
  getAdminAccount,
  resetAdminAccount,
  uploadAdminAvatar,
} from '@/api/auth/authApi';
import {AUTH_ERROR_CODE, USER_ERROR_CODE} from '@/api/auth/errorCodes';
import type {ResetAdminAccountRequest} from '@/api/auth/types';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import AccountResetForm from '@/components/auth/AccountResetForm.vue';
import AdminAvatarCard from '@/components/auth/AdminAvatarCard.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {
  bootstrapStatus,
  adminUsername,
  hasAdminAvatar,
  adminAvatarUrl,
  refreshStatus,
  applyAdminAccount,
  clearLocalSession,
  setLoginNotice,
} = useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();

const loadingAccount = ref<boolean>(false);
const currentUsername = ref<string>(adminUsername.value ?? '');
const loadError = ref<string | null>(null);
const copiedInstanceId = ref<boolean>(false);

const uploadingAvatar = ref<boolean>(false);
const deletingAvatar = ref<boolean>(false);
const avatarError = ref<string | null>(null);

const submitting = ref<boolean>(false);
const submitError = ref<string | null>(null);

let fetchAbortController: AbortController | null = null;
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;

function abortFetch(): void {
  if (fetchAbortController) {
    fetchAbortController.abort();
    fetchAbortController = null;
  }
}

function clearSubmitError(): void {
  submitError.value = null;
}

function clearAvatarError(): void {
  avatarError.value = null;
}

function handleAvatarValidationError(message: string): void {
  avatarError.value = message;
}

async function copyInstanceId(): Promise<void> {
  const instanceId = bootstrapStatus.value?.instanceId;
  if (!instanceId) {
    return;
  }
  try {
    await navigator.clipboard.writeText(instanceId);
    copiedInstanceId.value = true;
    if (copyResetTimer !== null) {
      clearTimeout(copyResetTimer);
    }
    copyResetTimer = setTimeout(() => {
      copiedInstanceId.value = false;
      copyResetTimer = null;
    }, 1500);
  } catch {
    // 忽略剪贴板权限拒绝
  }
}

function resolveAvatarError(
  error: unknown,
  fallbackKey: 'settings.avatar.uploadError' | 'settings.avatar.deleteError',
): string {
  if (!(error instanceof ApiRequestError)) {
    return t(fallbackKey);
  }
  if (error.isNetworkError) {
    return t('settings.networkError');
  }
  switch (error.code) {
    case USER_ERROR_CODE.INVALID_AVATAR_FILE:
      return error.message || t('settings.account.errors.INVALID_AVATAR_FILE');
    case USER_ERROR_CODE.AVATAR_TOO_LARGE:
      return error.message || t('settings.account.errors.AVATAR_TOO_LARGE');
    default:
      return error.message || t(fallbackKey);
  }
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

/** 加载当前管理员账号信息并同步系统实例状态。 */
async function loadAccount(includeStatus = false): Promise<void> {
  if (loadingAccount.value) {
    return;
  }

  abortFetch();
  const controller = new AbortController();
  fetchAbortController = controller;
  loadingAccount.value = true;
  loadError.value = null;

  try {
    const [account] = await Promise.all([
      getAdminAccount(controller.signal),
      includeStatus || !bootstrapStatus.value
        ? refreshStatus().catch(() => undefined)
        : Promise.resolve(undefined),
    ]);
    if (controller.signal.aborted) {
      return;
    }
    currentUsername.value = account.username;
    applyAdminAccount(account);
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

/** 上传裁剪编码后的管理员头像并同步更新全局会话中的头像版本号。 */
async function handleAvatarUpload(blob: Blob, fileName: string): Promise<void> {
  if (uploadingAvatar.value || deletingAvatar.value || submitting.value) {
    return;
  }

  uploadingAvatar.value = true;
  avatarError.value = null;

  try {
    const account = await uploadAdminAvatar(blob, fileName);
    currentUsername.value = account.username;
    applyAdminAccount(account);
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    avatarError.value = resolveAvatarError(
      error,
      'settings.avatar.uploadError',
    );
  } finally {
    uploadingAvatar.value = false;
  }
}

/** 移除自定义头像并恢复默认占位图标。 */
async function handleAvatarDelete(): Promise<void> {
  if (uploadingAvatar.value || deletingAvatar.value || submitting.value) {
    return;
  }

  deletingAvatar.value = true;
  avatarError.value = null;

  try {
    const account = await deleteAdminAvatar();
    currentUsername.value = account.username;
    applyAdminAccount(account);
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    avatarError.value = resolveAvatarError(
      error,
      'settings.avatar.deleteError',
    );
  } finally {
    deletingAvatar.value = false;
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
  void loadAccount(false);
});

onUnmounted(() => {
  abortFetch();
  if (copyResetTimer !== null) {
    clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
});
</script>

<template>
  <div class="settings-view">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="secondary"
        size="sm"
        :loading="loadingAccount"
        :disabled="
          submitting || uploadingAvatar || deletingAvatar || loggingOut
        "
        @click="loadAccount(true)"
      >
        <RefreshCw v-if="!loadingAccount" :size="14" aria-hidden="true" />
        <span>{{ t('settings.refreshAction') }}</span>
      </FlButton>
    </Teleport>

    <header class="settings-view__header">
      <h1 class="settings-view__title">
        {{ t('settings.title') }}
      </h1>
    </header>

    <Transition name="fl-fade-slide">
      <FlAlert v-if="loadError" variant="error">
        {{ loadError }}
      </FlAlert>
    </Transition>

    <!-- 系统基本信息卡片 -->
    <FlCard v-if="bootstrapStatus" padding="lg" :elevated="false">
      <template #header>
        <div class="settings-card__heading">
          <h2 class="settings-card__title">
            {{ t('settings.systemInfo.title') }}
          </h2>
          <p class="settings-card__subtitle">
            {{ t('settings.systemInfo.subtitle') }}
          </p>
        </div>
      </template>

      <dl class="sys-info-list">
        <div class="sys-info-row">
          <dt class="sys-info-row__label">
            {{ t('session.instanceIdLabel') }}
          </dt>
          <dd class="sys-info-row__value">
            <code class="sys-info-row__code">
              {{ bootstrapStatus.instanceId }}
            </code>
            <button
              type="button"
              class="sys-info-copy-btn"
              :title="t('settings.systemInfo.copyId')"
              @click="copyInstanceId"
            >
              <Check v-if="copiedInstanceId" :size="12" aria-hidden="true" />
              <Copy v-else :size="12" aria-hidden="true" />
              <span>
                {{
                  copiedInstanceId
                    ? t('settings.systemInfo.copied')
                    : t('workflows.steps.copy')
                }}
              </span>
            </button>
          </dd>
        </div>

        <div class="sys-info-row">
          <dt class="sys-info-row__label">
            {{ t('session.instanceUrlLabel') }}
          </dt>
          <dd class="sys-info-row__value">
            <code v-if="bootstrapStatus.instanceUrl" class="sys-info-row__code">
              {{ bootstrapStatus.instanceUrl }}
            </code>
            <span v-else class="sys-info-row__muted">
              {{ t('settings.systemInfo.notConfigured') }}
            </span>
          </dd>
        </div>

        <div class="sys-info-row">
          <dt class="sys-info-row__label">
            {{ t('settings.systemInfo.statusLabel') }}
          </dt>
          <dd class="sys-info-row__value">
            <span class="sys-info-phase">
              <span class="sys-info-phase__dot" aria-hidden="true" />
              <span class="sys-info-phase__text">
                {{ t(`settings.systemInfo.phases.${bootstrapStatus.phase}`) }}
              </span>
            </span>
          </dd>
        </div>
      </dl>
    </FlCard>

    <AdminAvatarCard
      :avatar-url="adminAvatarUrl"
      :has-avatar="hasAdminAvatar"
      :uploading="uploadingAvatar"
      :deleting="deletingAvatar"
      :disabled="submitting || loggingOut"
      :error-message="avatarError"
      @upload="handleAvatarUpload"
      @delete="handleAvatarDelete"
      @validation-error="handleAvatarValidationError"
      @clear-error="clearAvatarError"
    />

    <FlCard padding="lg" :elevated="false">
      <template #header>
        <div class="settings-card__heading">
          <h2 class="settings-card__title">
            {{ t('settings.account.title') }}
          </h2>
          <p class="settings-card__subtitle">
            {{ t('settings.account.subtitle') }}
          </p>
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
  gap: var(--fl-space-4);
}

.settings-view__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  flex-wrap: wrap;
}

.settings-view__title {
  font-size: 1.125rem;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

.settings-card__heading {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.settings-card__title {
  font-size: 0.90625rem;
  font-weight: 600;
  letter-spacing: -0.01em;
  color: var(--fl-fg-primary);
}

.settings-card__subtitle {
  font-size: 0.78125rem;
  line-height: 1.5;
  color: var(--fl-fg-secondary);
  max-width: 600px;
}

/* 系统基本信息键值列表 */
.sys-info-list {
  margin: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-md);
  overflow: hidden;
}

.sys-info-row {
  display: grid;
  grid-template-columns: 160px minmax(0, 1fr);
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
}

.sys-info-row:last-child {
  border-bottom: none;
}

.sys-info-row__label {
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.sys-info-row__value {
  margin: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  min-width: 0;
}

.sys-info-row__code {
  font-family: var(--fl-font-mono);
  font-size: 0.78125rem;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sys-info-row__muted {
  font-size: 0.78125rem;
  color: var(--fl-fg-muted);
}

.sys-info-phase {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}

.sys-info-phase__dot {
  width: 7px;
  height: 7px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-status-ok);
  flex-shrink: 0;
}

.sys-info-phase__text {
  font-size: 0.8125rem;
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.sys-info-copy-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 1.5rem;
  padding: 0 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 0.71875rem;
  font-weight: 500;
  cursor: pointer;
  flex-shrink: 0;
  transition:
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.sys-info-copy-btn:hover {
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-strong);
  background-color: var(--fl-bg-surface);
}

@media (max-width: 640px) {
  .sys-info-row {
    grid-template-columns: 1fr;
    gap: 4px;
  }
}
</style>
