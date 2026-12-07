<script setup lang="ts">
/**
 * 设备节点与终端接入路由视图。
 * 对接 Flowloom Core `/api/v1/agents` 增删查与临时注册凭证轮询接口，
 * 支持查看/移除已注册设备节点（以主机名作为展示名称，展示操作系统 Logo、平台、版本与在线状态并定时静默轮询刷新），
 * 并优先使用内存缓存实现零闪屏切回与后台静默刷新。
 */

import {
  ChevronRight,
  Laptop,
  LoaderCircle,
  Plus,
  RefreshCw,
  Star,
  Trash2,
} from '@lucide/vue';
import {onMounted, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {
  clearDefaultAgent,
  createAgentRegistration,
  deleteAgent,
  getAgentRegistrationStatus,
  listAgents,
  setDefaultAgent,
} from '@/api/agent/agentApi';
import {AGENT_ERROR_CODE} from '@/api/agent/errorCodes';
import {
  AGENT_REGISTRATION_STATUS,
  AGENT_TRANSPORT,
  type AddAgentRegistrationResponse,
  type AgentItem,
  type AgentRegistrationStatus,
} from '@/api/agent/types';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import AgentOsIcon from '@/components/agent/AgentOsIcon.vue';
import AgentRegistrationCard from '@/components/agent/AgentRegistrationCard.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAgentsCache} from '@/composables/useAgentsCache';
import {useAuthSession} from '@/composables/useAuthSession';
import {useConsoleShell} from '@/composables/useConsoleShell';
import {ROUTE_NAMES} from '@/router/routes';
import {
  formatAgentPlatform,
  formatAgentVersion,
  isAgentItemOnline,
  parseAgentTags,
  resolveAgentDisplayName,
} from '@/utils/agentDisplay';

const STATUS_POLL_INTERVAL_MS = 3000;
const DEVICES_POLL_INTERVAL_MS = 10000;
const ONLINE_CLOCK_INTERVAL_MS = 15000;

const {t} = useI18n();
const router = useRouter();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut} = useConsoleShell();
const {
  cachedAgents,
  hasLoadedList,
  cacheAgentList,
  setCachedDefaultAgent,
  removeCachedAgent,
} = useAgentsCache();

const creating = ref<boolean>(false);
const checkingStatus = ref<boolean>(false);
const loadingAgents = ref<boolean>(false);
const deletingId = ref<string | null>(null);
const updatingDefaultId = ref<string | null>(null);
const confirmDeleteId = ref<string | null>(null);
const nowMs = ref<number>(Date.now());

const createError = ref<string | null>(null);
const statusError = ref<string | null>(null);
const listError = ref<string | null>(null);
const deleteError = ref<string | null>(null);
const defaultError = ref<string | null>(null);

const agents = ref<AgentItem[]>([...cachedAgents.value]);
const activeRegistration = ref<AddAgentRegistrationResponse | null>(null);
const registrationStatus = ref<AgentRegistrationStatus>(
  AGENT_REGISTRATION_STATUS.PENDING,
);

let pollTimer: ReturnType<typeof setInterval> | null = null;
let devicesPollTimer: ReturnType<typeof setInterval> | null = null;
let onlineClockTimer: ReturnType<typeof setInterval> | null = null;
let statusAbortController: AbortController | null = null;
let listAbortController: AbortController | null = null;
let pollingAgents = false;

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

function stopDevicesPolling(): void {
  if (devicesPollTimer !== null) {
    clearInterval(devicesPollTimer);
    devicesPollTimer = null;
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
  if (error.code === AGENT_ERROR_CODE.DEFAULT_AGENT_NOT_CONFIGURED) {
    return t('devices.errors.DEFAULT_AGENT_NOT_CONFIGURED');
  }
  if (error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED) {
    return t('devices.errors.INSTANCE_NOT_INITIALIZED');
  }
  return t(fallbackKey);
}

function displayName(agent: AgentItem): string {
  return resolveAgentDisplayName(agent, t('devices.list.unnamedDevice'));
}

function checkOnline(agent: AgentItem): boolean {
  return isAgentItemOnline(agent, nowMs.value);
}

function formatOnlineStatusText(agent: AgentItem): string {
  if (!checkOnline(agent)) {
    return t('devices.list.offline');
  }
  if (
    agent.transport === AGENT_TRANSPORT.WS ||
    agent.transport === AGENT_TRANSPORT.HTTP
  ) {
    return `${t('devices.list.online')} · ${agent.transport}`;
  }
  return t('devices.list.online');
}

/** 处理 401 会话失效或 403 实例未初始化跳转。 */
async function handleAuthOrBootstrapRedirect(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    stopPolling();
    stopDevicesPolling();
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
    stopDevicesPolling();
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

/** 加载当前实例下的已注册 Agent 设备列表；静默轮询时不显示加载态也不打断当前交互。 */
async function loadAgents(silent: boolean): Promise<void> {
  if (silent) {
    if (
      document.visibilityState === 'hidden' ||
      loadingAgents.value ||
      pollingAgents
    ) {
      return;
    }
    pollingAgents = true;
  } else {
    abortListFetch();
    loadingAgents.value = true;
    listError.value = null;
  }

  const controller = new AbortController();
  listAbortController = controller;

  try {
    const response = await listAgents(controller.signal);
    nowMs.value = Date.now();
    listError.value = null;
    agents.value = [...response.agents];
    cacheAgentList(response.agents);
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      return;
    }
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    listError.value = resolveAgentErrorMessage(error, 'devices.list.loadError');
  } finally {
    if (silent) {
      pollingAgents = false;
    } else {
      loadingAgents.value = false;
    }
    if (listAbortController === controller) {
      listAbortController = null;
    }
  }
}

function fetchAgents(): void {
  void loadAgents(false);
}

function startDevicesPolling(): void {
  stopDevicesPolling();
  devicesPollTimer = setInterval(() => {
    void loadAgents(true);
  }, DEVICES_POLL_INTERVAL_MS);
}

function handleVisibilityChange(): void {
  if (document.visibilityState === 'visible') {
    void loadAgents(true);
    startDevicesPolling();
  } else {
    stopDevicesPolling();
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
    if (
      error instanceof ApiRequestError &&
      error.code === AGENT_ERROR_CODE.INVALID_REGISTRATION_TOKEN
    ) {
      registrationStatus.value = AGENT_REGISTRATION_STATUS.EXPIRED;
      stopPolling();
    }
    statusError.value = resolveAgentErrorMessage(error, 'devices.statusError');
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

/** 调用 POST /api/v1/agents/registrations 生成新的一次性注册凭证并开始状态轮询。 */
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

async function handleOpenDetail(agentId: string): Promise<void> {
  await router.push({
    name: ROUTE_NAMES.DEVICE_DETAIL,
    params: {agentId},
  });
}

/** 设置或取消默认执行 Agent 设备。 */
async function handleToggleDefault(agent: AgentItem): Promise<void> {
  if (updatingDefaultId.value || deletingId.value) {
    return;
  }

  updatingDefaultId.value = agent.id;
  defaultError.value = null;

  try {
    if (agent.isDefault) {
      await clearDefaultAgent();
      agents.value = agents.value.map((item) => ({
        ...item,
        isDefault: false,
      }));
      setCachedDefaultAgent(null);
    } else {
      const updated = await setDefaultAgent(agent.id);
      const nextDefaultId = updated.agentId ?? agent.id;
      agents.value = agents.value
        .map((item) =>
          item.id === nextDefaultId && updated.agent
            ? updated.agent
            : {...item, isDefault: item.id === nextDefaultId},
        )
        .sort((a, b) => Number(Boolean(b.isDefault)) - Number(Boolean(a.isDefault)));
      setCachedDefaultAgent(nextDefaultId, updated.agent);
    }
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    defaultError.value = resolveAgentErrorMessage(
      error,
      'devices.list.defaultError',
    );
  } finally {
    updatingDefaultId.value = null;
  }
}

function requestDelete(agentId: string): void {
  deleteError.value = null;
  confirmDeleteId.value = agentId;
}

function cancelDelete(): void {
  confirmDeleteId.value = null;
}

/** 调用 DELETE /api/v1/agents/{agentId} 移除已注册设备记录。 */
async function confirmDelete(agentId: string): Promise<void> {
  if (deletingId.value) {
    return;
  }

  deletingId.value = agentId;
  deleteError.value = null;

  try {
    await deleteAgent(agentId);
    agents.value = agents.value.filter((item) => item.id !== agentId);
    removeCachedAgent(agentId);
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
      removeCachedAgent(agentId);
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

onMounted(() => {
  if (hasLoadedList.value) {
    void loadAgents(true);
  } else {
    fetchAgents();
  }
  startDevicesPolling();
  document.addEventListener('visibilitychange', handleVisibilityChange);
  onlineClockTimer = setInterval(() => {
    nowMs.value = Date.now();
  }, ONLINE_CLOCK_INTERVAL_MS);
});

onUnmounted(() => {
  stopPolling();
  stopDevicesPolling();
  abortListFetch();
  document.removeEventListener('visibilitychange', handleVisibilityChange);
  if (onlineClockTimer !== null) {
    clearInterval(onlineClockTimer);
    onlineClockTimer = null;
  }
});
</script>

<template>
  <div class="devices-view">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="secondary"
        size="sm"
        :loading="loadingAgents"
        :disabled="loggingOut || Boolean(deletingId) || Boolean(updatingDefaultId)"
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
    </Teleport>

    <header class="devices-view__header">
      <h1 class="devices-view__title">{{ t('devices.title') }}</h1>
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

    <Transition name="fl-fade-slide">
      <FlAlert v-if="defaultError" variant="error">
        {{ defaultError }}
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
          <h2 class="devices-list__title">{{ t('devices.list.title') }}</h2>
          <FlBadge variant="outline">
            {{ t('devices.list.countLabel', {count: agents.length}) }}
          </FlBadge>
        </div>
      </template>

      <ul class="devices-list">
        <li v-for="agent in agents" :key="agent.id" class="devices-list__item">
          <div class="devices-list__identity">
            <span class="devices-list__icon" aria-hidden="true">
              <AgentOsIcon :os="agent.os" :size="17" />
            </span>
            <div class="devices-list__meta">
              <div class="devices-list__title-row">
                <button
                  type="button"
                  class="devices-list__name-btn"
                  :title="displayName(agent)"
                  @click="handleOpenDetail(agent.id)"
                >
                  {{ displayName(agent) }}
                </button>
                <FlBadge
                  v-if="agent.isDefault"
                  variant="outline"
                  class="devices-list__default-badge"
                >
                  <Star :size="11" aria-hidden="true" />
                  <span>{{ t('devices.list.defaultBadge') }}</span>
                </FlBadge>
                <FlBadge
                  v-for="tag in parseAgentTags(agent.tag)"
                  :key="tag"
                  variant="muted"
                  class="devices-list__tag"
                >
                  {{ tag }}
                </FlBadge>
              </div>

              <div class="devices-list__submeta">
                <span
                  :class="[
                    'devices-list__status',
                    {'devices-list__status--online': checkOnline(agent)},
                  ]"
                >
                  <span
                    :class="[
                      'devices-list__status-dot',
                      {
                        'devices-list__status-dot--online': checkOnline(agent),
                      },
                    ]"
                    aria-hidden="true"
                  />
                  <span>{{ formatOnlineStatusText(agent) }}</span>
                </span>
                <span
                  v-if="formatAgentPlatform(agent.os, agent.arch)"
                  class="devices-list__meta-item"
                >
                  {{ formatAgentPlatform(agent.os, agent.arch) }}
                </span>
                <span
                  v-if="formatAgentVersion(agent.agentVersion)"
                  class="devices-list__meta-item"
                >
                  {{ formatAgentVersion(agent.agentVersion) }}
                </span>
              </div>
            </div>
          </div>

          <div class="devices-list__actions">
            <FlButton
              :variant="agent.isDefault ? 'ghost' : 'secondary'"
              size="sm"
              :loading="updatingDefaultId === agent.id"
              :disabled="Boolean(deletingId) || Boolean(updatingDefaultId)"
              @click="handleToggleDefault(agent)"
            >
              <Star
                v-if="updatingDefaultId !== agent.id"
                :size="13"
                aria-hidden="true"
              />
              <span>
                {{
                  agent.isDefault
                    ? t('devices.list.clearDefaultAction')
                    : t('devices.list.setDefaultAction')
                }}
              </span>
            </FlButton>

            <FlButton
              variant="secondary"
              size="sm"
              :disabled="Boolean(deletingId) || Boolean(updatingDefaultId)"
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
              :disabled="Boolean(deletingId) || Boolean(updatingDefaultId)"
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
  font-size: 1.125rem;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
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
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-4);
}

.devices-list__title {
  font-size: 1rem;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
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
  padding: 12px 0;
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
  height: 2.25rem;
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
  gap: 5px;
  min-width: 0;
  flex: 1 1 auto;
}

.devices-list__title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px var(--fl-space-2);
  min-width: 0;
}

.devices-list__name-btn {
  padding: 0;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
  color: var(--fl-fg-primary);
  font-size: 0.90625rem;
  font-weight: 600;
  letter-spacing: -0.01em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}

.devices-list__name-btn:hover {
  text-decoration: underline;
}

.devices-list__default-badge {
  height: 1.25rem;
  padding: 0 8px;
  font-size: 0.6875rem;
  background-color: var(--fl-accent-subtle);
  border-color: var(--fl-accent-border);
  color: var(--fl-accent);
}

.devices-list__tag {
  height: 1.25rem;
  padding: 0 8px;
  font-size: 0.6875rem;
}

.devices-list__submeta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px var(--fl-space-3);
  min-width: 0;
}

.devices-list__status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
  white-space: nowrap;
}

.devices-list__status--online {
  color: var(--fl-fg-secondary);
}

.devices-list__status-dot {
  position: relative;
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-status-neutral);
  opacity: 0.55;
  flex-shrink: 0;
}

.devices-list__status-dot--online {
  background-color: var(--fl-status-ok);
  opacity: 1;
}

.devices-list__status-dot--online::after {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: inherit;
  background-color: var(--fl-status-ok);
  animation: devices-online-ping 1.8s cubic-bezier(0, 0, 0.2, 1) infinite;
}

.devices-list__meta-item {
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
  white-space: nowrap;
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
  font-size: 0.84375rem;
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
  height: 2.75rem;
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
  font-size: 1rem;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.devices-empty__description {
  margin-top: var(--fl-space-2);
  max-width: 440px;
  font-size: 0.84375rem;
  line-height: 1.6;
  color: var(--fl-fg-secondary);
}

.devices-empty__cta {
  margin-top: var(--fl-space-6);
}

@keyframes devices-online-ping {
  0% {
    transform: scale(1);
    opacity: 0.75;
  }
  75%,
  100% {
    transform: scale(2.2);
    opacity: 0;
  }
}

@keyframes devices-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
