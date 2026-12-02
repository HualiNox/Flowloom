<script setup lang="ts">
/**
 * 设备节点与终端接入路由视图。
 * 对接 Flowloom Core `/api/v1/agent` 增删查与临时注册凭证轮询接口，
 * 生成一次性注册凭证并自动轮询状态，在凭证被使用后携带返回的 `agentId` 自动跳转至设备详情页支持查看/移除已注册设备节点，以及生成一次性注册凭证并在完成后自动跳转至设备详情页。
 */

import {
  Check,
  ChevronRight,
  Copy,
  Laptop,
  LoaderCircle,
  Plus,
  RefreshCw,
  Trash2,
} from '@lucide/vue';
import {onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {
  createAgentRegistration,
  deleteAgent,
  getAgentRegistrationStatus,
  listAgents,
} from '@/api/agent/agentApi';
import {AGENT_ERROR_CODE} from '@/api/agent/errorCodes';
import {
  AGENT_REGISTRATION_STATUS,
  type AddAgentRegistrationResponse,
  type AgentItem,
  type AgentRegistrationStatus,
} from '@/api/agent/types';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import AgentRegistrationCard from '@/components/agent/AgentRegistrationCard.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import ConsoleLayout from '@/layouts/ConsoleLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const STATUS_POLL_INTERVAL_MS = 3000;

const {t, locale} = useI18n();
const router = useRouter();
const {bootstrapStatus, refreshStatus, signOut, clearLocalSession} =
  useAuthSession();

const creating = ref<boolean>(false);
const checkingStatus = ref<boolean>(false);
const loadingAgents = ref<boolean>(false);
const deletingId = ref<string | null>(null);
const confirmDeleteId = ref<string | null>(null);
const copiedAgentId = ref<string | null>(null);
const loggingOut = ref<boolean>(false);

const createError = ref<string | null>(null);
const statusError = ref<string | null>(null);
const listError = ref<string | null>(null);
const deleteError = ref<string | null>(null);

const agents = ref<AgentItem[]>([]);
const activeRegistration = ref<AddAgentRegistrationResponse | null>(null);
const registrationStatus = ref<AgentRegistrationStatus>(
  AGENT_REGISTRATION_STATUS.PENDING,
);

let pollTimer: ReturnType<typeof setInterval> | null = null;
let statusAbortController: AbortController | null = null;
let listAbortController: AbortController | null = null;
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;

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

function abortListFetch(): void {
  if (listAbortController) {
    listAbortController.abort();
    listAbortController = null;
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
  if (error.code === AGENT_ERROR_CODE.INVALID_AGENT_ID) {
    return t('devices.errors.INVALID_AGENT_ID');
  }
  if (error.code === AGENT_ERROR_CODE.AGENT_NOT_FOUND) {
    return t('devices.errors.AGENT_NOT_FOUND');
  }
  if (error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED) {
    return t('devices.errors.INSTANCE_NOT_INITIALIZED');
  }
  return t(fallbackKey);
}

function formatCreatedAt(value: string | null): string {
  if (!value) {
    return t('devices.list.unknownTime');
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return t('devices.list.unknownTime');
  }
  return new Intl.DateTimeFormat(locale.value, {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(date);
}

/** 处理 401 会话失效或 403 实例未初始化跳转。 */
async function handleAuthOrBootstrapRedirect(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    stopPolling();
    abortListFetch();
    clearLocalSession();
    await router.replace({name: ROUTE_NAMES.LOGIN});
    return true;
  }
  if (
    error.status === 403 &&
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
  ) {
    stopPolling();
    abortListFetch();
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

/** 加载当前实例下的已注册 Agent 设备列表。 */
async function fetchAgents(): Promise<void> {
  abortListFetch();
  listAbortController = new AbortController();
  loadingAgents.value = true;
  listError.value = null;

  try {
    const response = await listAgents(listAbortController.signal);
    agents.value = [...response.agents];
    if (
      confirmDeleteId.value &&
      !agents.value.some((item) => item.id === confirmDeleteId.value)
    ) {
      confirmDeleteId.value = null;
    }
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      return;
    }
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    listError.value = resolveAgentErrorMessage(error, 'devices.list.loadError');
  } finally {
    loadingAgents.value = false;
    listAbortController = null;
  }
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

async function copyAgentId(agentId: string): Promise<void> {
  if (!navigator.clipboard?.writeText) {
    return;
  }

  try {
    await navigator.clipboard.writeText(agentId);
    copiedAgentId.value = agentId;
    if (copyResetTimer !== null) {
      clearTimeout(copyResetTimer);
    }
    copyResetTimer = setTimeout(() => {
      copiedAgentId.value = null;
      copyResetTimer = null;
    }, 1800);
  } catch {
    // 受限浏览器环境拒绝剪贴板写入时静默忽略
  }
}

async function handleOpenDetail(agentId: string): Promise<void> {
  await router.push({
    name: ROUTE_NAMES.DEVICE_DETAIL,
    params: {agentId},
  });
}

function requestDelete(agentId: string): void {
  deleteError.value = null;
  confirmDeleteId.value = agentId;
}

function cancelDelete(): void {
  confirmDeleteId.value = null;
}

/** 调用 DELETE /api/v1/agent/{agentId} 移除已注册设备记录。 */
async function confirmDelete(agentId: string): Promise<void> {
  if (deletingId.value) {
    return;
  }

  deletingId.value = agentId;
  deleteError.value = null;

  try {
    await deleteAgent(agentId);
    agents.value = agents.value.filter((item) => item.id !== agentId);
    confirmDeleteId.value = null;
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    if (
      error instanceof ApiRequestError &&
      error.code === AGENT_ERROR_CODE.AGENT_NOT_FOUND
    ) {
      agents.value = agents.value.filter((item) => item.id !== agentId);
      confirmDeleteId.value = null;
      return;
    }
    deleteError.value = resolveAgentErrorMessage(
      error,
      'devices.list.deleteError',
    );
  } finally {
    deletingId.value = null;
  }
}

/** 退出管理员会话并返回登录页。 */
async function handleLogout(): Promise<void> {
  if (loggingOut.value) {
    return;
  }

  loggingOut.value = true;
  stopPolling();
  abortListFetch();

  try {
    await signOut();
  } finally {
    loggingOut.value = false;
    await router.replace({name: ROUTE_NAMES.LOGIN});
  }
}

onMounted(() => {
  void fetchAgents();
});

onUnmounted(() => {
  stopPolling();
  abortListFetch();
  if (copyResetTimer !== null) {
    clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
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
        variant="secondary"
        size="sm"
        :loading="loadingAgents"
        :disabled="loggingOut || Boolean(deletingId)"
        @click="fetchAgents"
      >
        <RefreshCw v-if="!loadingAgents" :size="14" aria-hidden="true" />
        <span>{{ t('devices.refreshAction') }}</span>
      </FlButton>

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

      <Transition name="fl-fade-slide">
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
      </Transition>

      <Transition name="fl-fade-slide">
        <FlAlert v-if="deleteError" variant="error">
          {{ deleteError }}
        </FlAlert>
      </Transition>

      <FlAlert v-if="listError" variant="error">
        <div class="devices-list-error">
          <span>{{ listError }}</span>
          <FlButton variant="secondary" size="sm" @click="fetchAgents">
            {{ t('devices.list.retry') }}
          </FlButton>
        </div>
      </FlAlert>

      <FlCard v-if="agents.length > 0" padding="lg" :elevated="false">
        <template #header>
          <div class="devices-list__header">
            <div class="devices-list__heading">
              <h2 class="devices-list__title">{{ t('devices.list.title') }}</h2>
              <p class="devices-list__subtitle">
                {{ t('devices.list.subtitle') }}
              </p>
            </div>
            <FlBadge variant="outline">
              {{ t('devices.list.countLabel', {count: agents.length}) }}
            </FlBadge>
          </div>
        </template>

        <ul class="devices-list">
          <li
            v-for="agent in agents"
            :key="agent.id"
            class="devices-list__item"
          >
            <div class="devices-list__identity">
              <span class="devices-list__icon" aria-hidden="true">
                <Laptop :size="16" />
              </span>
              <div class="devices-list__meta">
                <button
                  type="button"
                  class="devices-list__id-btn"
                  :title="agent.id"
                  @click="handleOpenDetail(agent.id)"
                >
                  <code>{{ agent.id }}</code>
                </button>
                <span class="devices-list__timestamp">
                  {{ t('devices.list.createdAtLabel') }} ·
                  {{ formatCreatedAt(agent.createdAt) }}
                </span>
              </div>
            </div>

            <div class="devices-list__actions">
              <FlButton
                variant="ghost"
                size="sm"
                :disabled="Boolean(deletingId)"
                @click="copyAgentId(agent.id)"
              >
                <Check
                  v-if="copiedAgentId === agent.id"
                  :size="13"
                  aria-hidden="true"
                />
                <Copy v-else :size="13" aria-hidden="true" />
                <span>
                  {{
                    copiedAgentId === agent.id
                      ? t('devices.list.copied')
                      : t('devices.list.copyId')
                  }}
                </span>
              </FlButton>

              <FlButton
                variant="secondary"
                size="sm"
                :disabled="Boolean(deletingId)"
                @click="handleOpenDetail(agent.id)"
              >
                <span>{{ t('devices.list.viewDetail') }}</span>
                <ChevronRight :size="14" aria-hidden="true" />
              </FlButton>

              <template v-if="confirmDeleteId === agent.id">
                <FlButton
                  variant="danger"
                  size="sm"
                  :loading="deletingId === agent.id"
                  @click="confirmDelete(agent.id)"
                >
                  <span>{{ t('devices.list.confirmDelete') }}</span>
                </FlButton>
                <FlButton
                  variant="ghost"
                  size="sm"
                  :disabled="deletingId === agent.id"
                  @click="cancelDelete"
                >
                  <span>{{ t('devices.list.cancelDelete') }}</span>
                </FlButton>
              </template>

              <FlButton
                v-else
                variant="ghost"
                size="sm"
                :aria-label="t('devices.list.deleteAction')"
                :title="t('devices.list.deleteAction')"
                :disabled="Boolean(deletingId)"
                @click="requestDelete(agent.id)"
              >
                <Trash2 :size="14" aria-hidden="true" />
                <span>{{ t('devices.list.deleteAction') }}</span>
              </FlButton>
            </div>
          </li>
        </ul>
      </FlCard>

      <section v-else-if="loadingAgents" class="devices-loading">
        <LoaderCircle class="devices-loading__spinner" :size="20" />
        <span>{{ t('devices.list.loading') }}</span>
      </section>

      <section
        v-else-if="!activeRegistration && !listError"
        class="devices-empty"
      >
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

.devices-list-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--fl-space-3);
}

.devices-list__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--fl-space-4);
}

.devices-list__heading {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.devices-list__title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.devices-list__subtitle {
  font-size: 13px;
  color: var(--fl-fg-secondary);
}

.devices-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
}

.devices-list__item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--fl-space-4);
  padding: var(--fl-space-4) 0;
  border-bottom: 1px solid var(--fl-border-subtle);
}

.devices-list__item:first-child {
  padding-top: 0;
}

.devices-list__item:last-child {
  padding-bottom: 0;
  border-bottom: none;
}

.devices-list__identity {
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  min-width: 0;
  flex: 1 1 280px;
}

.devices-list__icon {
  width: 36px;
  height: 36px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.devices-list__meta {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.devices-list__id-btn {
  padding: 0;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
  color: var(--fl-fg-primary);
  font-size: 13px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}

.devices-list__id-btn:hover {
  text-decoration: underline;
}

.devices-list__id-btn code {
  font-size: 12.5px;
  color: inherit;
}

.devices-list__timestamp {
  font-size: 12px;
  color: var(--fl-fg-muted);
}

.devices-list__actions {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.devices-loading {
  min-height: 220px;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--fl-space-3);
  font-size: 13.5px;
  color: var(--fl-fg-secondary);
}

.devices-loading__spinner {
  animation: devices-spin 0.8s linear infinite;
}

.devices-empty {
  min-height: 340px;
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

@keyframes devices-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
