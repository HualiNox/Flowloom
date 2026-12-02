<script setup lang="ts">
/**
 * 已注册设备节点详情视图。
 * 对接 Flowloom Core `GET /api/v1/agent/{agentId}` 与 `DELETE /api/v1/agent/{agentId}` 接口，
 * 展示设备身份标识、注册时间并支持安全移除设备，同时为后续能力模块预留结构化画布。
 */

import {
  ArrowLeft,
  Check,
  Copy,
  Cpu,
  Laptop,
  LoaderCircle,
  RefreshCw,
  Terminal,
  Trash2,
  Workflow,
} from '@lucide/vue';
import {computed, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRoute, useRouter} from 'vue-router';
import {deleteAgent, getAgent} from '@/api/agent/agentApi';
import {AGENT_ERROR_CODE} from '@/api/agent/errorCodes';
import type {AgentItem} from '@/api/agent/types';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import ConsoleLayout from '@/layouts/ConsoleLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t, locale} = useI18n();
const route = useRoute();
const router = useRouter();
const {bootstrapStatus, refreshStatus, signOut, clearLocalSession} =
  useAuthSession();

const loading = ref<boolean>(false);
const notFound = ref<boolean>(false);
const loadError = ref<string | null>(null);
const deleteError = ref<string | null>(null);
const confirmDelete = ref<boolean>(false);
const deleting = ref<boolean>(false);
const loggingOut = ref<boolean>(false);
const copied = ref<boolean>(false);

const agent = ref<AgentItem | null>(null);

let fetchAbortController: AbortController | null = null;
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;

const agentId = computed<string>(() => {
  const raw = route.params.agentId;
  if (typeof raw === 'string') {
    return raw;
  }
  return Array.isArray(raw) ? (raw[0] ?? '') : '';
});

const formattedCreatedAt = computed<string>(() => {
  const value = agent.value?.createdAt;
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
});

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

/** 从 Core 获取指定 Agent 设备详情。 */
async function fetchAgentDetail(): Promise<void> {
  const id = agentId.value;
  if (!id) {
    agent.value = null;
    notFound.value = true;
    return;
  }

  abortFetch();
  fetchAbortController = new AbortController();
  loading.value = true;
  notFound.value = false;
  loadError.value = null;
  deleteError.value = null;
  confirmDelete.value = false;

  try {
    const detail = await getAgent(id, fetchAbortController.signal);
    if (agentId.value !== id) {
      return;
    }
    agent.value = detail;
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      return;
    }
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    agent.value = null;
    if (
      error instanceof ApiRequestError &&
      (error.status === 404 ||
        error.code === AGENT_ERROR_CODE.AGENT_NOT_FOUND ||
        error.code === AGENT_ERROR_CODE.INVALID_AGENT_ID)
    ) {
      notFound.value = true;
      return;
    }
    loadError.value = resolveErrorMessage(error, 'deviceDetail.loadError');
  } finally {
    loading.value = false;
    fetchAbortController = null;
  }
}

async function copyAgentId(): Promise<void> {
  const id = agent.value?.id ?? agentId.value;
  if (!id || !navigator.clipboard?.writeText) {
    return;
  }

  try {
    await navigator.clipboard.writeText(id);
    copied.value = true;
    if (copyResetTimer !== null) {
      clearTimeout(copyResetTimer);
    }
    copyResetTimer = setTimeout(() => {
      copied.value = false;
      copyResetTimer = null;
    }, 1800);
  } catch {
    // 受限浏览器环境拒绝剪贴板写入时静默忽略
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
    await router.replace({name: ROUTE_NAMES.DEVICES});
  } catch (error) {
    if (await handleAuthOrBootstrapRedirect(error)) {
      return;
    }
    if (
      error instanceof ApiRequestError &&
      error.code === AGENT_ERROR_CODE.AGENT_NOT_FOUND
    ) {
      await router.replace({name: ROUTE_NAMES.DEVICES});
      return;
    }
    deleteError.value = resolveErrorMessage(error, 'deviceDetail.deleteError');
  } finally {
    deleting.value = false;
  }
}

/** 退出管理员会话并返回登录页。 */
async function handleLogout(): Promise<void> {
  if (loggingOut.value) {
    return;
  }

  loggingOut.value = true;
  abortFetch();

  try {
    await signOut();
  } finally {
    loggingOut.value = false;
    await router.replace({name: ROUTE_NAMES.LOGIN});
  }
}

watch(
  agentId,
  () => {
    void fetchAgentDetail();
  },
  {immediate: true},
);

onUnmounted(() => {
  abortFetch();
  if (copyResetTimer !== null) {
    clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
});
</script>

<template>
  <ConsoleLayout
    :title="t('deviceDetail.title')"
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
    </template>

    <div class="device-detail-view">
      <header class="device-detail-view__header">
        <div class="device-detail-view__heading">
          <h1 class="device-detail-view__title">
            {{ t('deviceDetail.title') }}
          </h1>
          <p class="device-detail-view__subtitle">
            {{ t('deviceDetail.subtitle') }}
          </p>
        </div>

        <FlBadge v-if="agent" variant="solid">
          <span class="device-detail-view__badge-dot" aria-hidden="true" />
          <span>{{ t('deviceDetail.registeredBadge') }}</span>
        </FlBadge>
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
                  :disabled="deleting"
                  @click="confirmDelete = true"
                >
                  <Trash2 :size="14" aria-hidden="true" />
                  <span>{{ t('deviceDetail.deleteAction') }}</span>
                </FlButton>
              </div>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.agentIdLabel') }}
              </span>
              <div class="device-identity__value-row">
                <code class="device-identity__value">{{ agent.id }}</code>
                <FlButton variant="secondary" size="sm" @click="copyAgentId">
                  <Check v-if="copied" :size="13" aria-hidden="true" />
                  <Copy v-else :size="13" aria-hidden="true" />
                  <span>
                    {{
                      copied
                        ? t('deviceDetail.copied')
                        : t('deviceDetail.copyAgentId')
                    }}
                  </span>
                </FlButton>
              </div>
            </div>

            <div class="device-identity__field">
              <span class="device-identity__label">
                {{ t('deviceDetail.createdAtLabel') }}
              </span>
              <span class="device-identity__meta-text">
                {{ formattedCreatedAt }}
              </span>
            </div>
          </div>
        </FlCard>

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
              <Cpu :size="13" aria-hidden="true" />
              <span>{{ t('deviceDetail.empty.modules.telemetry') }}</span>
            </span>
            <span class="device-detail-empty__chip">
              <Terminal :size="13" aria-hidden="true" />
              <span>{{ t('deviceDetail.empty.modules.terminal') }}</span>
            </span>
            <span class="device-detail-empty__chip">
              <Workflow :size="13" aria-hidden="true" />
              <span>{{ t('deviceDetail.empty.modules.tasks') }}</span>
            </span>
          </div>
        </section>
      </template>
    </div>
  </ConsoleLayout>
</template>

<style scoped>
.device-detail-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-6);
}

.device-detail-view__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--fl-space-4);
  flex-wrap: wrap;
}

.device-detail-view__heading {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.device-detail-view__title {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.device-detail-view__subtitle {
  font-size: 13.5px;
  color: var(--fl-fg-secondary);
}

.device-detail-view__badge-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: currentColor;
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
  font-size: 13.5px;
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
  font-size: 12.5px;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.device-identity__danger-actions {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
}

.device-identity__field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.device-identity__label {
  font-size: 12px;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.device-identity__value-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
  padding: 6px 6px 6px var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.device-identity__value {
  font-size: 12.5px;
  color: var(--fl-fg-primary);
  word-break: break-all;
  min-width: 0;
}

.device-identity__meta-text {
  font-size: 13px;
  color: var(--fl-fg-primary);
}

.device-detail-empty {
  min-height: 320px;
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

.device-detail-empty__emblem {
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

.device-detail-empty__title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.device-detail-empty__description {
  margin-top: var(--fl-space-2);
  max-width: 460px;
  font-size: 13.5px;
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
  height: 28px;
  padding: 0 var(--fl-space-3);
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  font-size: 12px;
  color: var(--fl-fg-muted);
}

@keyframes device-detail-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
