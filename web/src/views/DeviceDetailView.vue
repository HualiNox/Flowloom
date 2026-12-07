<script setup lang="ts">
/**
 * 已注册设备节点详情视图。
 * 对接 Flowloom Core `GET /api/v1/agents/{agentId}` 与 `DELETE /api/v1/agents/{agentId}` 接口，
 * 展示设备基本信息（主机名、操作系统 Logo、平台、版本、标签、指纹、ID、时间记录）、系统运行状态快照与远程登录终端，
 * 并结合内存缓存与定时静默轮询实现零闪屏切入与实时同步。
 */

import {
  ArrowLeft,
  Check,
  Laptop,
  LoaderCircle,
  RefreshCw,
  Star,
  Trash2,
  Workflow,
} from '@lucide/vue';
import {computed, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRoute, useRouter} from 'vue-router';
import {
  clearDefaultAgent,
  deleteAgent,
  getAgent,
  setDefaultAgent,
} from '@/api/agent/agentApi';
import {AGENT_ERROR_CODE} from '@/api/agent/errorCodes';
import {AGENT_TRANSPORT, type AgentItem} from '@/api/agent/types';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import AgentOsIcon from '@/components/agent/AgentOsIcon.vue';
import AgentSnapshotCard from '@/components/agent/AgentSnapshotCard.vue';
import AgentTerminalCard from '@/components/agent/AgentTerminalCard.vue';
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
  formatFuzzyRelativeTime,
  isAgentItemOnline,
  parseAgentTags,
  resolveAgentDisplayName,
} from '@/utils/agentDisplay';

const DEVICE_POLL_INTERVAL_MS = 10000;
const CLOCK_TICK_INTERVAL_MS = 15000;

type CopyableIdentityField = 'agentId' | 'fingerprint';

const {t, locale} = useI18n();
const route = useRoute();
const router = useRouter();
const {refreshStatus, clearLocalSession} = useAuthSession();
const {topbarActionsTarget, loggingOut, setPageTitle} = useConsoleShell();
const {
  getCachedAgentDetail,
  cacheAgentDetail,
  setCachedDefaultAgent,
  removeCachedAgent,
} = useAgentsCache();

const loading = ref<boolean>(false);
const notFound = ref<boolean>(false);
const loadError = ref<string | null>(null);
const deleteError = ref<string | null>(null);
const defaultError = ref<string | null>(null);
const updatingDefault = ref<boolean>(false);
const confirmDelete = ref<boolean>(false);
const deleting = ref<boolean>(false);
const copiedField = ref<CopyableIdentityField | null>(null);
const nowMs = ref<number>(Date.now());

const agent = ref<AgentItem | null>(null);

let fetchAbortController: AbortController | null = null;
let devicePollTimer: ReturnType<typeof setInterval> | null = null;
let clockTickTimer: ReturnType<typeof setInterval> | null = null;
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;
let pollingDetail = false;

const agentId = computed<string>(() => {
  const raw = route.params.agentId;
  if (typeof raw === 'string') {
    return raw;
  }
  return Array.isArray(raw) ? (raw[0] ?? '') : '';
});

const displayTitle = computed<string>(() =>
  agent.value
    ? resolveAgentDisplayName(agent.value, t('deviceDetail.title'))
    : t('deviceDetail.title'),
);

const hostnameText = computed<string>(() =>
  agent.value
    ? resolveAgentDisplayName(agent.value, t('deviceDetail.unnamedDevice'))
    : t('deviceDetail.unnamedDevice'),
);

const isOnline = computed<boolean>(() =>
  isAgentItemOnline(agent.value, nowMs.value),
);

const statusBadgeText = computed<string>(() => {
  if (!isOnline.value) {
    return t('deviceDetail.offlineBadge');
  }
  const transport = agent.value?.transport;
  if (transport === AGENT_TRANSPORT.WS || transport === AGENT_TRANSPORT.HTTP) {
    return `${t('deviceDetail.onlineBadge')} · ${transport}`;
  }
  return t('deviceDetail.onlineBadge');
});

const tags = computed<string[]>(() => parseAgentTags(agent.value?.tag));

const platformText = computed<string>(
  () =>
    formatAgentPlatform(agent.value?.os, agent.value?.arch) ??
    t('deviceDetail.unknownValue'),
);

const versionText = computed<string>(
  () =>
    formatAgentVersion(agent.value?.agentVersion) ??
    t('deviceDetail.unknownValue'),
);

function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return t('deviceDetail.unknownTime');
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return t('deviceDetail.unknownTime');
  }
  return new Intl.DateTimeFormat(locale.value, {
    dateStyle: 'medium',
    timeStyle: 'medium',
  }).format(date);
}

const formattedLastActive = computed<string>(() =>
  formatFuzzyRelativeTime(
    agent.value?.lastHeartbeatAt,
    locale.value,
    nowMs.value,
    {
      noActivity: t('deviceDetail.noActivity'),
      unknownTime: t('deviceDetail.unknownTime'),
      fewSecondsAgo: t('deviceDetail.fewSecondsAgo'),
      fewMinutesAgo: t('deviceDetail.fewMinutesAgo'),
    },
  ),
);

const formattedLastActiveExact = computed<string | undefined>(() => {
  const value = agent.value?.lastHeartbeatAt;
  if (!value) {
    return undefined;
  }
  return formatDateTime(value);
});

const formattedCreatedAt = computed<string>(() =>
  formatDateTime(agent.value?.createdAt),
);

const formattedUpdatedAt = computed<string>(() =>
  formatDateTime(agent.value?.updatedAt),
);

function stopDevicePolling(): void {
  if (devicePollTimer !== null) {
    clearInterval(devicePollTimer);
    devicePollTimer = null;
  }
}

function abortFetch(): void {
  if (fetchAbortController) {
    fetchAbortController.abort();
    fetchAbortController = null;
  }
}

function resolveErrorMessage(error: unknown, fallbackKey: string): string {
  if (!(error instanceof ApiRequestError)) {
    return t(fallbackKey);
  }
  if (error.isNetworkError) {
    return t('devices.networkError');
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

/** 处理 401 会话失效或 403 实例未初始化跳转。 */
async function handleAuthOrBootstrapRedirect(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    stopDevicePolling();
    abortFetch();
    clearLocalSession();
    await router.replace({name: ROUTE_NAMES.LOGIN});
    return true;
  }
  if (
    error.status === 403 &&
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
  ) {
    stopDevicePolling();
    abortFetch();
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

/** 从 Core 获取指定 Agent 设备详情；静默轮询时不闪烁加载态也不重置删除确认状态。 */
async function loadAgentDetail(silent: boolean): Promise<void> {
  const id = agentId.value;
  if (!id) {
    agent.value = null;
    notFound.value = true;
    return;
  }

  if (silent) {
    if (
      document.visibilityState === 'hidden' ||
      loading.value ||
      pollingDetail ||
      deleting.value ||
      notFound.value
    ) {
      return;
    }
    pollingDetail = true;
  } else {
    abortFetch();
    loading.value = true;
    notFound.value = false;
    loadError.value = null;
    deleteError.value = null;
    defaultError.value = null;
    confirmDelete.value = false;
  }

  const controller = new AbortController();
  fetchAbortController = controller;

  try {
    const detail = await getAgent(id, controller.signal);
    if (agentId.value !== id) {
      return;
    }
    nowMs.value = Date.now();
    loadError.value = null;
    notFound.value = false;
    agent.value = detail;
    cacheAgentDetail(detail);
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      return;
    }
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    if (
      error instanceof ApiRequestError &&
      (error.status === 404 ||
        error.code === AGENT_ERROR_CODE.AGENT_NOT_FOUND ||
        error.code === AGENT_ERROR_CODE.INVALID_AGENT_ID)
    ) {
      agent.value = null;
      loadError.value = null;
      notFound.value = true;
      removeCachedAgent(id);
      return;
    }
    if (!silent) {
      agent.value = null;
    }
    loadError.value = resolveErrorMessage(error, 'deviceDetail.loadError');
  } finally {
    if (silent) {
      pollingDetail = false;
    } else {
      loading.value = false;
    }
    if (fetchAbortController === controller) {
      fetchAbortController = null;
    }
  }
}

function fetchAgentDetail(): void {
  void loadAgentDetail(false);
}

function startDevicePolling(): void {
  stopDevicePolling();
  devicePollTimer = setInterval(() => {
    void loadAgentDetail(true);
  }, DEVICE_POLL_INTERVAL_MS);
}

function handleVisibilityChange(): void {
  if (document.visibilityState === 'visible') {
    void loadAgentDetail(true);
    startDevicePolling();
  } else {
    stopDevicePolling();
  }
}

async function copyIdentityValue(
  field: CopyableIdentityField,
  value: string,
): Promise<void> {
  if (!value || !navigator.clipboard?.writeText) {
    return;
  }

  try {
    await navigator.clipboard.writeText(value);
    copiedField.value = field;
    if (copyResetTimer !== null) {
      clearTimeout(copyResetTimer);
    }
    copyResetTimer = setTimeout(() => {
      copiedField.value = null;
      copyResetTimer = null;
    }, 1800);
  } catch {
    // 受限浏览器环境拒绝剪贴板写入时静默忽略
  }
}

async function handleToggleDefault(): Promise<void> {
  const current = agent.value;
  if (!current || updatingDefault.value || deleting.value) {
    return;
  }

  updatingDefault.value = true;
  defaultError.value = null;

  try {
    if (current.isDefault) {
      await clearDefaultAgent();
      const updatedItem: AgentItem = {...current, isDefault: false};
      agent.value = updatedItem;
      setCachedDefaultAgent(null, updatedItem);
    } else {
      const updated = await setDefaultAgent(current.id);
      const updatedItem: AgentItem = updated.agent ?? {
        ...current,
        isDefault: true,
      };
      agent.value = updatedItem;
      setCachedDefaultAgent(updated.agentId ?? current.id, updatedItem);
    }
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    defaultError.value = resolveErrorMessage(error, 'deviceDetail.defaultError');
  } finally {
    updatingDefault.value = false;
  }
}

async function handleBackToDevices(): Promise<void> {
  await router.push({name: ROUTE_NAMES.DEVICES});
}

async function handleConfirmDelete(): Promise<void> {
  const id = agent.value?.id ?? agentId.value;
  if (!id || deleting.value) {
    return;
  }

  deleting.value = true;
  deleteError.value = null;

  try {
    await deleteAgent(id);
    removeCachedAgent(id);
    await router.replace({name: ROUTE_NAMES.DEVICES});
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    if (
      error instanceof ApiRequestError &&
      error.code === AGENT_ERROR_CODE.AGENT_NOT_FOUND
    ) {
      removeCachedAgent(id);
      await router.replace({name: ROUTE_NAMES.DEVICES});
      return;
    }
    deleteError.value = resolveErrorMessage(error, 'deviceDetail.deleteError');
  } finally {
    deleting.value = false;
  }
}

watch(
  displayTitle,
  (title) => {
    setPageTitle(title);
  },
  {immediate: true},
);

watch(
  agentId,
  (id) => {
    abortFetch();
    copiedField.value = null;
    const cached = getCachedAgentDetail(id);
    if (cached) {
      agent.value = cached;
      notFound.value = false;
      loadError.value = null;
      deleteError.value = null;
      defaultError.value = null;
      confirmDelete.value = false;
      loading.value = false;
      void loadAgentDetail(true);
    } else {
      agent.value = null;
      fetchAgentDetail();
    }
    startDevicePolling();
  },
  {immediate: true},
);

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange);
  clockTickTimer = setInterval(() => {
    nowMs.value = Date.now();
  }, CLOCK_TICK_INTERVAL_MS);
});

onUnmounted(() => {
  setPageTitle(null);
  stopDevicePolling();
  abortFetch();
  document.removeEventListener('visibilitychange', handleVisibilityChange);
  if (clockTickTimer !== null) {
    clearInterval(clockTickTimer);
    clockTickTimer = null;
  }
  if (copyResetTimer !== null) {
    clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
});
</script>

<template>
  <div class="device-detail-view">
    <Teleport v-if="topbarActionsTarget" :to="topbarActionsTarget">
      <FlButton
        variant="secondary"
        size="sm"
        :loading="loading"
        :disabled="loggingOut || deleting"
        @click="fetchAgentDetail"
      >
        <RefreshCw v-if="!loading" :size="14" aria-hidden="true" />
        <span>{{ t('deviceDetail.refresh') }}</span>
      </FlButton>

      <FlButton
        variant="secondary"
        size="sm"
        :disabled="loggingOut || deleting"
        @click="handleBackToDevices"
      >
        <ArrowLeft :size="14" aria-hidden="true" />
        <span>{{ t('deviceDetail.backToDevices') }}</span>
      </FlButton>
    </Teleport>

    <header class="device-detail-view__header">
      <div class="device-detail-view__identity">
        <span
          v-if="agent"
          class="device-detail-view__os-icon"
          aria-hidden="true"
        >
          <AgentOsIcon :os="agent.os" :size="19" />
        </span>
        <h1 class="device-detail-view__title">{{ displayTitle }}</h1>
      </div>

      <div v-if="agent" class="device-detail-view__badges">
        <FlBadge
          v-if="agent.isDefault"
          variant="outline"
          class="device-detail-view__default-badge"
        >
          <Star :size="11" aria-hidden="true" />
          <span>{{ t('deviceDetail.defaultBadge') }}</span>
        </FlBadge>

        <FlBadge :variant="isOnline ? 'outline' : 'muted'">
          <span
            :class="[
              'device-detail-view__badge-dot',
              {'device-detail-view__badge-dot--online': isOnline},
            ]"
            aria-hidden="true"
          />
          <span>{{ statusBadgeText }}</span>
        </FlBadge>
      </div>
    </header>

    <Transition name="fl-fade-slide">
      <FlAlert v-if="loadError" variant="error">
        {{ loadError }}
      </FlAlert>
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

    <section v-if="loading && !agent" class="device-detail-loading">
      <LoaderCircle class="device-detail-loading__spinner" :size="20" />
      <span>{{ t('deviceDetail.loading') }}</span>
    </section>

    <section v-else-if="notFound" class="device-detail-empty">
      <div class="device-detail-empty__emblem" aria-hidden="true">
        <Laptop :size="20" />
      </div>
      <h2 class="device-detail-empty__title">
        {{ t('deviceDetail.notFoundTitle') }}
      </h2>
      <p class="device-detail-empty__description">
        {{ t('deviceDetail.notFoundDescription') }}
      </p>
      <FlButton
        class="device-detail-empty__cta"
        variant="primary"
        size="md"
        @click="handleBackToDevices"
      >
        <ArrowLeft :size="15" aria-hidden="true" />
        <span>{{ t('deviceDetail.backToDevices') }}</span>
      </FlButton>
    </section>

    <template v-else-if="agent">
      <FlCard padding="md" :elevated="false">
        <div class="device-identity">
          <div class="device-identity__header">
            <span class="device-identity__title">
              {{ t('deviceDetail.identityCardTitle') }}
            </span>

            <div class="device-identity__danger-actions">
              <FlButton
                v-if="!confirmDelete"
                :variant="agent.isDefault ? 'ghost' : 'secondary'"
                size="sm"
                :loading="updatingDefault"
                :disabled="deleting || updatingDefault"
                @click="handleToggleDefault"
              >
                <Star v-if="!updatingDefault" :size="13" aria-hidden="true" />
                <span>
                  {{
                    agent.isDefault
                      ? t('deviceDetail.clearDefaultAction')
                      : t('deviceDetail.setDefaultAction')
                  }}
                </span>
              </FlButton>

              <template v-if="confirmDelete">
                <FlButton
                  variant="danger"
                  size="sm"
                  :loading="deleting"
                  @click="handleConfirmDelete"
                >
                  <span>{{ t('deviceDetail.confirmDelete') }}</span>
                </FlButton>
                <FlButton
                  variant="ghost"
                  size="sm"
                  :disabled="deleting"
                  @click="confirmDelete = false"
                >
                  <span>{{ t('deviceDetail.cancelDelete') }}</span>
                </FlButton>
              </template>
              <FlButton
                v-else
                variant="ghost"
                size="sm"
                :disabled="deleting || updatingDefault"
                @click="confirmDelete = true"
              >
                <Trash2 :size="14" aria-hidden="true" />
                <span>{{ t('deviceDetail.deleteAction') }}</span>
              </FlButton>
            </div>
          </div>

          <div class="device-identity__grid">
            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.hostnameLabel') }}
              </span>
              <span class="device-identity__meta-text">
                {{ hostnameText }}
              </span>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.platformLabel') }}
              </span>
              <span class="device-identity__meta-text">
                {{ platformText }}
              </span>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.versionLabel') }}
              </span>
              <span class="device-identity__meta-text">
                {{ versionText }}
              </span>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.lastActiveLabel') }}
              </span>
              <span
                class="device-identity__meta-text"
                :title="formattedLastActiveExact"
              >
                {{ formattedLastActive }}
              </span>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.createdAtLabel') }}
              </span>
              <span class="device-identity__meta-text">
                {{ formattedCreatedAt }}
              </span>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.updatedAtLabel') }}
              </span>
              <span class="device-identity__meta-text">
                {{ formattedUpdatedAt }}
              </span>
            </div>
          </div>

          <div class="device-identity__field">
            <span class="device-identity__label">
              {{ t('deviceDetail.tagsLabel') }}
            </span>
            <div v-if="tags.length > 0" class="device-identity__tags">
              <FlBadge v-for="tag in tags" :key="tag" variant="outline">
                {{ tag }}
              </FlBadge>
            </div>
            <span v-else class="device-identity__meta-text">
              {{ t('deviceDetail.noTags') }}
            </span>
          </div>

          <div class="device-identity__field">
            <span class="device-identity__label">
              {{ t('deviceDetail.agentIdLabel') }}
            </span>
            <button
              type="button"
              class="device-identity__value-box device-identity__value-box--interactive"
              :title="
                copiedField === 'agentId'
                  ? t('deviceDetail.copied')
                  : t('deviceDetail.clickToCopy')
              "
              @click="copyIdentityValue('agentId', agent.id)"
            >
              <code class="device-identity__value">{{ agent.id }}</code>
              <span
                v-if="copiedField === 'agentId'"
                class="device-identity__copy-feedback"
              >
                <Check :size="13" aria-hidden="true" />
                <span>{{ t('deviceDetail.copied') }}</span>
              </span>
            </button>
          </div>

          <div v-if="agent.fingerprint" class="device-identity__field">
            <span class="device-identity__label">
              {{ t('deviceDetail.fingerprintLabel') }}
            </span>
            <button
              type="button"
              class="device-identity__value-box device-identity__value-box--interactive"
              :title="
                copiedField === 'fingerprint'
                  ? t('deviceDetail.copied')
                  : t('deviceDetail.clickToCopy')
              "
              @click="copyIdentityValue('fingerprint', agent.fingerprint)"
            >
              <code class="device-identity__value">{{
                agent.fingerprint
              }}</code>
              <span
                v-if="copiedField === 'fingerprint'"
                class="device-identity__copy-feedback"
              >
                <Check :size="13" aria-hidden="true" />
                <span>{{ t('deviceDetail.copied') }}</span>
              </span>
            </button>
          </div>
        </div>
      </FlCard>

      <AgentSnapshotCard :snapshot="agent.snapshot" />

      <AgentTerminalCard
        :agent-id="agent.id"
        :online="isOnline"
        :transport="agent.transport"
      />

      <section class="device-detail-empty">
        <div class="device-detail-empty__emblem" aria-hidden="true">
          <Laptop :size="20" />
        </div>
        <h2 class="device-detail-empty__title">
          {{ t('deviceDetail.empty.title') }}
        </h2>
        <p class="device-detail-empty__description">
          {{ t('deviceDetail.empty.description') }}
        </p>

        <div class="device-detail-empty__modules">
          <span class="device-detail-empty__chip">
            <Workflow :size="13" aria-hidden="true" />
            <span>{{ t('deviceDetail.empty.modules.tasks') }}</span>
          </span>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.device-detail-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-6);
}

.device-detail-view__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-4);
  flex-wrap: wrap;
}

.device-detail-view__identity {
  display: flex;
  align-items: center;
  gap: var(--fl-space-3);
  min-width: 0;
}

.device-detail-view__os-icon {
  width: 40px;
  height: 2.5rem;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.device-detail-view__title {
  font-size: 1.125rem;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

.device-detail-view__badges {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.device-detail-view__default-badge {
  background-color: var(--fl-accent-subtle);
  border-color: var(--fl-accent-border);
  color: var(--fl-accent);
}

.device-detail-view__badge-dot {
  position: relative;
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-status-neutral);
  opacity: 0.6;
}

.device-detail-view__badge-dot--online {
  background-color: var(--fl-status-ok);
  opacity: 1;
}

.device-detail-view__badge-dot--online::after {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: inherit;
  background-color: var(--fl-status-ok);
  animation: device-detail-online-ping 1.8s cubic-bezier(0, 0, 0.2, 1) infinite;
}

.device-detail-loading {
  min-height: 240px;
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

.device-detail-loading__spinner {
  animation: device-detail-spin 0.8s linear infinite;
}

.device-identity {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.device-identity__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--fl-space-3);
}

.device-identity__title {
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.device-identity__danger-actions {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
}

.device-identity__grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--fl-space-4);
}

.device-identity__field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.device-identity__label {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.device-identity__tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.device-identity__value-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  width: 100%;
  padding: 8px var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  text-align: left;
}

.device-identity__value-box--interactive {
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.device-identity__value-box--interactive:hover {
  border-color: var(--fl-border-default);
  background-color: var(--fl-bg-muted);
}

.device-identity__value-box--interactive:focus-visible {
  outline: none;
  box-shadow: var(--fl-focus-ring);
}

.device-identity__value {
  font-size: 0.78125rem;
  color: var(--fl-fg-primary);
  word-break: break-all;
  min-width: 0;
}

.device-identity__copy-feedback {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.device-identity__meta-text {
  font-size: 0.8125rem;
  color: var(--fl-fg-primary);
}

.device-detail-empty {
  min-height: 280px;
  padding: var(--fl-space-8) var(--fl-space-6);
  border-radius: var(--fl-radius-lg);
  border: 1px dashed var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
}

.device-detail-empty__emblem {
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

.device-detail-empty__title {
  font-size: 1rem;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.device-detail-empty__description {
  margin-top: var(--fl-space-2);
  max-width: 460px;
  font-size: 0.84375rem;
  line-height: 1.6;
  color: var(--fl-fg-secondary);
}

.device-detail-empty__cta {
  margin-top: var(--fl-space-6);
}

.device-detail-empty__modules {
  margin-top: var(--fl-space-6);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.device-detail-empty__chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 1.75rem;
  padding: 0 var(--fl-space-3);
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}

@keyframes device-detail-online-ping {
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

@keyframes device-detail-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
