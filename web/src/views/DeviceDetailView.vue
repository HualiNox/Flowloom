<script setup lang="ts">
/**
 * 已注册设备节点详情视图。
 * 承接设备注册完成后从 `/devices` 自动跳转的落地页，展示设备唯一标识（Ed25519 公钥），
 * 并为后续状态监控、终端能力与任务调度模块预留结构化画布。
 */

import {
  ArrowLeft,
  Check,
  Copy,
  Cpu,
  Laptop,
  Terminal,
  Workflow,
} from '@lucide/vue';
import {computed, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRoute, useRouter} from 'vue-router';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import ConsoleLayout from '@/layouts/ConsoleLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const route = useRoute();
const router = useRouter();
const {bootstrapStatus, signOut} = useAuthSession();

const loggingOut = ref<boolean>(false);
const copied = ref<boolean>(false);
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;

const agentId = computed<string>(() => {
  const raw = route.params.agentId;
  if (typeof raw === 'string') {
    return raw;
  }
  return Array.isArray(raw) ? (raw[0] ?? '') : '';
});

async function copyAgentId(): Promise<void> {
  if (!agentId.value || !navigator.clipboard?.writeText) {
    return;
  }

  try {
    await navigator.clipboard.writeText(agentId.value);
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

onUnmounted(() => {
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
        :disabled="loggingOut"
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

        <FlBadge variant="solid">
          <span class="device-detail-view__badge-dot" aria-hidden="true" />
          <span>{{ t('deviceDetail.registeredBadge') }}</span>
        </FlBadge>
      </header>

      <FlCard padding="md" :elevated="false">
        <div class="device-identity">
          <span class="device-identity__title">
            {{ t('deviceDetail.identityCardTitle') }}
          </span>
          <div class="device-identity__field">
            <span class="device-identity__label">
              {{ t('deviceDetail.agentIdLabel') }}
            </span>
            <div class="device-identity__value-row">
              <code class="device-identity__value">{{ agentId }}</code>
              <FlButton
                variant="secondary"
                size="sm"
                :disabled="!agentId"
                @click="copyAgentId"
              >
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

.device-identity {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
}

.device-identity__title {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--fl-fg-muted);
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
</style>
