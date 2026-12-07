<script setup lang="ts">
/**
 * 临时设备注册凭证卡片组件。
 * 展示 Core 下发的实例访问 URL、一次性注册 Token、可直接执行的 CLI 命令，
 * 以及当前凭证的实时状态（PENDING / USED / EXPIRED）与握手流程说明。
 */

import {Check, Clock, Copy, RefreshCw, Terminal, X} from '@lucide/vue';
import {computed, onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {
  AGENT_REGISTRATION_STATUS,
  type AddAgentRegistrationResponse,
  type AgentRegistrationStatus,
} from '@/api/agent/types';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';

type CopyTarget = 'command' | 'url' | 'token';

interface AgentRegistrationCardProps {
  /** POST /api/v1/agents/registrations 返回的注册凭证与实例地址。 */
  registration: AddAgentRegistrationResponse;
  /** 当前轮询到的注册 Token 状态。 */
  status: AgentRegistrationStatus;
  /** 是否正在手动或自动查询最新状态。 */
  checkingStatus?: boolean;
  /** 是否正在重新生成新凭证。 */
  regenerating?: boolean;
  /** 状态查询错误文案（如有）。 */
  statusError?: string | null;
}

const props = withDefaults(defineProps<AgentRegistrationCardProps>(), {
  checkingStatus: false,
  regenerating: false,
  statusError: null,
});

const emit = defineEmits<{
  /** 手动刷新当前 Token 状态。 */
  refreshStatus: [];
  /** 重新生成一条新的临时注册凭证。 */
  regenerate: [];
  /** 收起当前注册面板。 */
  dismiss: [];
}>();

const {t} = useI18n();
const copiedTarget = ref<CopyTarget | null>(null);
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;

const cliCommand = computed(
  () =>
    `flowloom register --url ${props.registration.url} --token ${props.registration.token}`,
);

const statusBadgeVariant = computed<'solid' | 'outline' | 'muted'>(() => {
  if (props.status === AGENT_REGISTRATION_STATUS.USED) {
    return 'solid';
  }
  if (props.status === AGENT_REGISTRATION_STATUS.EXPIRED) {
    return 'muted';
  }
  return 'outline';
});

const isPending = computed(
  () => props.status === AGENT_REGISTRATION_STATUS.PENDING,
);

const isBusy = computed(() => props.checkingStatus || props.regenerating);

async function copyText(target: CopyTarget, value: string): Promise<void> {
  if (!navigator.clipboard?.writeText) {
    return;
  }

  try {
    await navigator.clipboard.writeText(value);
    copiedTarget.value = target;
    if (copyResetTimer !== null) {
      clearTimeout(copyResetTimer);
    }
    copyResetTimer = setTimeout(() => {
      copiedTarget.value = null;
      copyResetTimer = null;
    }, 1800);
  } catch {
    // 受限浏览器环境拒绝剪贴板写入时静默忽略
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
  <FlCard padding="lg">
    <template #header>
      <div class="reg-card__header">
        <div class="reg-card__heading">
          <div class="reg-card__title-row">
            <h2 class="reg-card__title">
              {{ t('devices.registration.title') }}
            </h2>
            <FlBadge :variant="statusBadgeVariant">
              <span
                v-if="isPending"
                class="reg-card__pulse-dot"
                aria-hidden="true"
              />
              <span>{{
                t(`devices.registration.status.${props.status}`)
              }}</span>
            </FlBadge>
          </div>
          <p class="reg-card__subtitle">
            {{ t('devices.registration.subtitle') }}
          </p>
        </div>

        <FlButton
          variant="ghost"
          size="sm"
          :aria-label="t('devices.registration.dismiss')"
          :title="t('devices.registration.dismiss')"
          :disabled="props.regenerating"
          @click="emit('dismiss')"
        >
          <X :size="15" aria-hidden="true" />
        </FlButton>
      </div>
    </template>

    <div class="reg-card__body">
      <Transition name="fl-fade-slide">
        <FlAlert v-if="props.statusError" variant="error">
          {{ props.statusError }}
        </FlAlert>

        <FlAlert
          v-else-if="props.status === AGENT_REGISTRATION_STATUS.USED"
          variant="success"
          :title="t('devices.registration.usedTitle')"
        >
          {{ t('devices.registration.usedDescription') }}
        </FlAlert>

        <FlAlert
          v-else-if="props.status === AGENT_REGISTRATION_STATUS.EXPIRED"
          variant="info"
          :title="t('devices.registration.expiredTitle')"
        >
          {{ t('devices.registration.expiredDescription') }}
        </FlAlert>
      </Transition>

      <div class="reg-card__command-box">
        <div class="reg-card__field-header">
          <span class="reg-card__field-label">
            <Terminal :size="14" aria-hidden="true" />
            <span>{{ t('devices.registration.commandLabel') }}</span>
          </span>
          <FlButton
            variant="ghost"
            size="sm"
            @click="copyText('command', cliCommand)"
          >
            <Check
              v-if="copiedTarget === 'command'"
              :size="14"
              aria-hidden="true"
            />
            <Copy v-else :size="14" aria-hidden="true" />
            <span>
              {{
                copiedTarget === 'command'
                  ? t('devices.registration.copied')
                  : t('devices.registration.copyCommand')
              }}
            </span>
          </FlButton>
        </div>

        <pre class="reg-card__command-code"><code>{{ cliCommand }}</code></pre>
      </div>

      <div class="reg-card__fields">
        <div class="reg-card__field">
          <span class="reg-card__field-title">
            {{ t('devices.registration.urlLabel') }}
          </span>
          <div class="reg-card__value-row">
            <code class="reg-card__value">{{ props.registration.url }}</code>
            <FlButton
              variant="secondary"
              size="sm"
              @click="copyText('url', props.registration.url)"
            >
              <Check
                v-if="copiedTarget === 'url'"
                :size="13"
                aria-hidden="true"
              />
              <Copy v-else :size="13" aria-hidden="true" />
              <span>
                {{
                  copiedTarget === 'url'
                    ? t('devices.registration.copied')
                    : t('devices.registration.copyUrl')
                }}
              </span>
            </FlButton>
          </div>
        </div>

        <div class="reg-card__field">
          <span class="reg-card__field-title">
            {{ t('devices.registration.tokenLabel') }}
          </span>
          <div class="reg-card__value-row">
            <code class="reg-card__value">{{ props.registration.token }}</code>
            <FlButton
              variant="secondary"
              size="sm"
              @click="copyText('token', props.registration.token)"
            >
              <Check
                v-if="copiedTarget === 'token'"
                :size="13"
                aria-hidden="true"
              />
              <Copy v-else :size="13" aria-hidden="true" />
              <span>
                {{
                  copiedTarget === 'token'
                    ? t('devices.registration.copied')
                    : t('devices.registration.copyToken')
                }}
              </span>
            </FlButton>
          </div>
        </div>
      </div>

      <div class="reg-card__protocol">
        <p class="reg-card__protocol-title">
          {{ t('devices.registration.protocolTitle') }}
        </p>
        <ol class="reg-card__protocol-list">
          <li>{{ t('devices.registration.protocolSteps.create') }}</li>
          <li>{{ t('devices.registration.protocolSteps.handshake') }}</li>
          <li>{{ t('devices.registration.protocolSteps.confirm') }}</li>
        </ol>
      </div>
    </div>

    <template #footer>
      <div class="reg-card__footer">
        <span class="reg-card__polling">
          <Clock :size="13" aria-hidden="true" />
          <span>
            {{
              isPending
                ? t('devices.registration.pollingHint')
                : t(`devices.registration.status.${props.status}`)
            }}
          </span>
        </span>

        <div class="reg-card__actions">
          <FlButton
            variant="secondary"
            size="sm"
            :loading="props.checkingStatus"
            :disabled="props.regenerating"
            @click="emit('refreshStatus')"
          >
            <RefreshCw
              v-if="!props.checkingStatus"
              :size="14"
              aria-hidden="true"
            />
            <span>{{ t('devices.registration.refreshStatus') }}</span>
          </FlButton>

          <FlButton
            variant="primary"
            size="sm"
            :loading="props.regenerating"
            :disabled="isBusy && !props.regenerating"
            @click="emit('regenerate')"
          >
            <span>{{ t('devices.registration.regenerate') }}</span>
          </FlButton>
        </div>
      </div>
    </template>
  </FlCard>
</template>

<style scoped>
.reg-card__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--fl-space-4);
}

.reg-card__heading {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.reg-card__title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--fl-space-3);
}

.reg-card__title {
  font-size: 1.0625rem;
  font-weight: 600;
  letter-spacing: -0.02em;
  color: var(--fl-fg-primary);
}

.reg-card__subtitle {
  font-size: 0.8125rem;
  line-height: 1.5;
  color: var(--fl-fg-secondary);
}

.reg-card__pulse-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-fg-primary);
  animation: reg-pulse 1.6s ease-in-out infinite;
}

.reg-card__body {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.reg-card__command-box {
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  overflow: hidden;
}

.reg-card__field-header {
  padding: var(--fl-space-2) var(--fl-space-3);
  border-bottom: 1px solid var(--fl-border-subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
}

.reg-card__field-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.reg-card__command-code {
  margin: 0;
  padding: var(--fl-space-3) var(--fl-space-4);
  overflow-x: auto;
  font-size: 0.78125rem;
  line-height: 1.6;
  color: var(--fl-fg-primary);
  word-break: break-all;
  white-space: pre-wrap;
}

.reg-card__fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: var(--fl-space-4);
}

.reg-card__field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.reg-card__field-title {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.reg-card__value-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
  padding: 6px 6px 6px var(--fl-space-3);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.reg-card__value {
  font-size: 0.75rem;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.reg-card__protocol {
  padding: var(--fl-space-4);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-2);
}

.reg-card__protocol-title {
  font-size: 0.78125rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.reg-card__protocol-list {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 0.78125rem;
  line-height: 1.55;
  color: var(--fl-fg-secondary);
}

.reg-card__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--fl-space-3);
}

.reg-card__polling {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}

.reg-card__actions {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-2);
}

@keyframes reg-pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.3;
  }
}
</style>
