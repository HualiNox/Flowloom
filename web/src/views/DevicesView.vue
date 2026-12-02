<script setup lang="ts">
/**
 * 设备节点与终端接入路由视图。
 * 对接 Flowloom Core `/api/v1/agent/add` 与 `/api/v1/agent/register/add/{token}/status` 接口，
 * 生成一次性注册凭证并自动轮询状态，在凭证被使用后携带返回的 `agentId` 自动跳转至设备详情页。
 */

import {Laptop, Plus} from '@lucide/vue';
import {onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {
  createAgentRegistration,
  getAgentRegistrationStatus,
} from '@/api/agent/agentApi';
import {AGENT_ERROR_CODE} from '@/api/agent/errorCodes';
import {
  AGENT_REGISTRATION_STATUS,
  type AddAgentRegistrationResponse,
  type AgentRegistrationStatus,
} from '@/api/agent/types';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import AgentRegistrationCard from '@/components/agent/AgentRegistrationCard.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import ConsoleLayout from '@/layouts/ConsoleLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const STATUS_POLL_INTERVAL_MS = 3000;

const {t} = useI18n();
const router = useRouter();
const {bootstrapStatus, refreshStatus, signOut, clearLocalSession} =
  useAuthSession();

const creating = ref<boolean>(false);
const checkingStatus = ref<boolean>(false);
const loggingOut = ref<boolean>(false);

const createError = ref<string | null>(null);
const statusError = ref<string | null>(null);

const activeRegistration = ref<AddAgentRegistrationResponse | null>(null);
const registrationStatus = ref<AgentRegistrationStatus>(
  AGENT_REGISTRATION_STATUS.PENDING,
);

let pollTimer: ReturnType<typeof setInterval> | null = null;
let statusAbortController: AbortController | null = null;

function stopPolling(): void {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  if (statusAbortController) {
    statusAbortController.abort();
    statusAbortController = null;
  }
}

function resolveAgentErrorMessage(error: unknown, fallbackKey: string): string {
  if (!(error instanceof ApiRequestError)) {
    return t(fallbackKey);
  }
  if (error.isNetworkError) {
    return t('devices.networkError');
  }
  if (error.code === AGENT_ERROR_CODE.INVALID_REGISTRATION_TOKEN) {
    return t('devices.errors.INVALID_REGISTRATION_TOKEN');
  }
  if (error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED) {
    return t('devices.errors.INSTANCE_NOT_INITIALIZED');
  }
  return t(fallbackKey);
}

/** 处理 401 会话失效或 403 实例未初始化跳转。 */
async function handleAuthOrBootstrapRedirect(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    stopPolling();
    clearLocalSession();
    await router.replace({name: ROUTE_NAMES.LOGIN});
    return true;
  }
  if (
    error.status === 403 &&
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
  ) {
    stopPolling();
    try {
      await refreshStatus();
    } catch {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
      return true;
    }
    await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
    return true;
  }
  return false;
}

/** 查询当前临时注册 Token 的最新状态；若已使用则携带返回的 `agentId` 自动跳转至设备详情页。 */
async function pollRegistrationStatus(): Promise<void> {
  const current = activeRegistration.value;
  if (!current || checkingStatus.value) {
    return;
  }

  checkingStatus.value = true;
  statusAbortController = new AbortController();

  try {
    const response = await getAgentRegistrationStatus(
      current.token,
      statusAbortController.signal,
    );
    // 忽略已被新凭证覆盖的过期响应
    if (activeRegistration.value?.token !== current.token) {
      return;
    }
    statusError.value = null;
    registrationStatus.value = response.status;
    if (response.status !== AGENT_REGISTRATION_STATUS.PENDING) {
      stopPolling();
    }
    if (
      response.status === AGENT_REGISTRATION_STATUS.USED &&
      response.agentId
    ) {
      activeRegistration.value = null;
      await router.push({
        name: ROUTE_NAMES.DEVICE_DETAIL,
        params: {agentId: response.agentId},
      });
    }
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      return;
    }
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    statusError.value = resolveAgentErrorMessage(error, 'devices.statusError');
    if (
      error instanceof ApiRequestError &&
      error.code === AGENT_ERROR_CODE.INVALID_REGISTRATION_TOKEN
    ) {
      stopPolling();
    }
  } finally {
    checkingStatus.value = false;
    statusAbortController = null;
  }
}

function startPolling(): void {
  stopPolling();
  pollTimer = setInterval(() => {
    void pollRegistrationStatus();
  }, STATUS_POLL_INTERVAL_MS);
}

/** 调用 POST /api/v1/agent/add 生成新的一次性注册凭证并开始状态轮询。 */
async function handleCreateRegistration(): Promise<void> {
  if (creating.value) {
    return;
  }

  creating.value = true;
  createError.value = null;
  statusError.value = null;
  stopPolling();

  try {
    const created = await createAgentRegistration();
    activeRegistration.value = created;
    registrationStatus.value = AGENT_REGISTRATION_STATUS.PENDING;
    startPolling();
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    createError.value = resolveAgentErrorMessage(error, 'devices.createError');
  } finally {
    creating.value = false;
  }
}

function handleDismissRegistration(): void {
  stopPolling();
  activeRegistration.value = null;
  statusError.value = null;
}

/** 退出管理员会话并返回登录页。 */
async function handleLogout(): Promise<void> {
  if (loggingOut.value) {
    return;
  }

  loggingOut.value = true;
  stopPolling();

  try {
    await signOut();
  } finally {
    loggingOut.value = false;
    await router.replace({name: ROUTE_NAMES.LOGIN});
  }
}

onUnmounted(() => {
  stopPolling();
});
</script>

<template>
  <ConsoleLayout
    :title="t('devices.title')"
    active-nav="devices"
    :instance-id="bootstrapStatus?.instanceId"
    :instance-url="bootstrapStatus?.instanceUrl"
    :logging-out="loggingOut"
    @logout="handleLogout"
  >
    <template #headerActions>
      <FlButton
        variant="primary"
        size="sm"
        :loading="creating"
        :disabled="loggingOut"
        @click="handleCreateRegistration"
      >
        <Plus v-if="!creating" :size="14" aria-hidden="true" />
        <span>
          {{ creating ? t('devices.creating') : t('devices.addAction') }}
        </span>
      </FlButton>
    </template>

    <div class="devices-view">
      <header class="devices-view__header">
        <h1 class="devices-view__title">{{ t('devices.title') }}</h1>
        <p class="devices-view__subtitle">{{ t('devices.subtitle') }}</p>
      </header>

      <Transition name="fl-fade-slide">
        <FlAlert v-if="createError" variant="error">
          {{ createError }}
        </FlAlert>
      </Transition>

      <Transition name="fl-fade-slide" mode="out-in">
        <AgentRegistrationCard
          v-if="activeRegistration"
          :key="activeRegistration.token"
          :registration="activeRegistration"
          :status="registrationStatus"
          :checking-status="checkingStatus"
          :regenerating="creating"
          :status-error="statusError"
          @refresh-status="pollRegistrationStatus"
          @regenerate="handleCreateRegistration"
          @dismiss="handleDismissRegistration"
        />

        <section v-else key="empty" class="devices-empty">
          <div class="devices-empty__emblem" aria-hidden="true">
            <Laptop :size="20" />
          </div>
          <h2 class="devices-empty__title">{{ t('devices.empty.title') }}</h2>
          <p class="devices-empty__description">
            {{ t('devices.empty.description') }}
          </p>
          <FlButton
            class="devices-empty__cta"
            variant="primary"
            size="md"
            :loading="creating"
            @click="handleCreateRegistration"
          >
            <Plus v-if="!creating" :size="15" aria-hidden="true" />
            <span>
              {{ creating ? t('devices.creating') : t('devices.empty.cta') }}
            </span>
          </FlButton>
        </section>
      </Transition>
    </div>
  </ConsoleLayout>
</template>

<style scoped>
.devices-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-6);
}

.devices-view__header {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.devices-view__title {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.devices-view__subtitle {
  font-size: 13.5px;
  color: var(--fl-fg-secondary);
}

.devices-empty {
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

.devices-empty__emblem {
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

.devices-empty__title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.devices-empty__description {
  margin-top: var(--fl-space-2);
  max-width: 440px;
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--fl-fg-secondary);
}

.devices-empty__cta {
  margin-top: var(--fl-space-6);
}
</style>
