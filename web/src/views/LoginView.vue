<script setup lang="ts">
/**
 * 登录路由视图：负责协调管理员登录请求与 API 地址配置；
 * 自动在浏览器本地持久化当前 API 地址与历史使用记录，登录成功后依据实例引导阶段进入控制台或向导。
 */

import {PlugZap, RotateCcw, Server} from '@lucide/vue';
import {computed, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import type {LoginRequest} from '@/api/auth/types';
import {
  ApiRequestError,
  getDefaultServerUrl,
  getServerUrlHistory,
  isMixedContentServerUrl,
  pingServer,
  recordServerUrlHistory,
  type ServerPingResult,
  validateServerUrl,
} from '@/api/common/httpClient';
import InitialSetupHint from '@/components/auth/InitialSetupHint.vue';
import LoginForm from '@/components/auth/LoginForm.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import FlInput from '@/components/base/FlInput.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import AuthLayout from '@/layouts/AuthLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {serverUrl, isInitialized, loginNotice, setServerUrl, signIn, setLoginNotice} =
  useAuthSession();

const defaultServerUrl = getDefaultServerUrl();
const serverUrlInput = ref<string>(serverUrl.value || defaultServerUrl);
const serverUrlHistory = ref<string[]>(getServerUrlHistory());
const serverUrlTouched = ref<boolean>(false);
const testingServer = ref<boolean>(false);
const serverTestResult = ref<ServerPingResult | null>(null);
const serverTestError = ref<string | null>(null);

const submitting = ref<boolean>(false);
const errorMessage = ref<string | null>(null);

const serverValidation = computed(() => validateServerUrl(serverUrlInput.value));

const serverUrlError = computed<string | undefined>(() => {
  if (!serverUrlTouched.value || serverValidation.value.valid) {
    return undefined;
  }
  return serverValidation.value.reason === 'protocol'
    ? t('login.serverUrlInvalidProtocol')
    : t('login.serverUrlInvalidFormat');
});

const showMixedContentWarning = computed<boolean>(() =>
  isMixedContentServerUrl(serverUrlInput.value),
);

const canResetServerUrl = computed<boolean>(
  () => serverUrlInput.value.trim() !== defaultServerUrl,
);

watch(serverUrlInput, () => {
  serverTestResult.value = null;
  serverTestError.value = null;
  if (errorMessage.value) {
    errorMessage.value = null;
  }
});

function clearError(): void {
  errorMessage.value = null;
}

function handleServerUrlBlur(): void {
  if (!serverValidation.value.valid) {
    return;
  }
  const normalized = setServerUrl(serverValidation.value.normalized);
  serverUrlInput.value = normalized;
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

async function handleTestServer(): Promise<void> {
  if (testingServer.value || submitting.value) {
    return;
  }
  serverUrlTouched.value = true;
  serverTestResult.value = null;
  serverTestError.value = null;

  if (!serverValidation.value.valid) {
    return;
  }

  const normalized = setServerUrl(serverValidation.value.normalized);
  serverUrlInput.value = normalized;

  testingServer.value = true;
  try {
    const result = await pingServer(normalized);
    serverUrlHistory.value = recordServerUrlHistory(normalized);
    serverTestResult.value = result;
  } catch (error) {
    if (error instanceof ApiRequestError && !error.isNetworkError && error.message) {
      serverTestError.value = error.message;
    } else {
      serverTestError.value = t('login.serverTestFailed');
    }
  } finally {
    testingServer.value = false;
  }
}

function handleResetServer(): void {
  if (testingServer.value || submitting.value) {
    return;
  }
  serverUrlTouched.value = false;
  serverUrlInput.value = defaultServerUrl;
  setServerUrl(defaultServerUrl);
  serverTestResult.value = null;
  serverTestError.value = null;
  errorMessage.value = null;
}

/** 提交管理员凭据并拉取当前实例引导状态，随后跳转至引导向导或控制台面板。 */
async function handleLoginSubmit(credentials: LoginRequest): Promise<void> {
  if (submitting.value) {
    return;
  }

  serverUrlTouched.value = true;
  if (!serverValidation.value.valid) {
    return;
  }

  submitting.value = true;
  errorMessage.value = null;

  try {
    const normalized = setServerUrl(serverValidation.value.normalized);
    serverUrlInput.value = normalized;
    await signIn(credentials);
    serverUrlHistory.value = recordServerUrlHistory(normalized);
    await router.replace({
      name: isInitialized.value ? ROUTE_NAMES.DASHBOARD : ROUTE_NAMES.BOOTSTRAP,
    });
  } catch (error) {
    errorMessage.value = resolveErrorMessage(error);
  } finally {
    submitting.value = false;
  }
}

onUnmounted(() => {
  setLoginNotice(null);
});
</script>

<template>
  <AuthLayout>
    <div class="login-view__stack">
      <FlCard>
        <template #header>
          <div class="login-view__heading">
            <h1 class="login-view__title">{{ t('login.title') }}</h1>
            <p class="login-view__subtitle">{{ t('login.subtitle') }}</p>
          </div>
        </template>

        <div class="login-view__body">
          <Transition name="fl-fade-slide">
            <FlAlert v-if="loginNotice === 'accountReset'" variant="success">
              {{ t('login.accountResetSuccess') }}
            </FlAlert>
          </Transition>

          <LoginForm
            :loading="submitting"
            :error-message="errorMessage"
            @submit="handleLoginSubmit"
            @clear-error="clearError"
          />

          <div class="login-view__divider" aria-hidden="true" />

          <section class="login-view__server-box">
            <div class="login-view__server-header">
              <label for="login-server-url" class="login-view__server-label">
                {{ t('login.serverUrlLabel') }}
              </label>
              <button
                v-if="canResetServerUrl"
                type="button"
                class="login-view__server-reset"
                :disabled="testingServer || submitting"
                @click="handleResetServer"
              >
                <RotateCcw :size="12" aria-hidden="true" />
                <span>{{ t('login.serverUrlReset') }}</span>
              </button>
            </div>

            <div class="login-view__server-row">
              <div class="login-view__server-input">
                <FlInput
                  id="login-server-url"
                  v-model="serverUrlInput"
                  name="serverUrl"
                  type="url"
                  inputmode="url"
                  autocomplete="url"
                  list="login-server-url-history"
                  :placeholder="t('login.serverUrlPlaceholder')"
                  :error="serverUrlError"
                  :disabled="submitting"
                  @blur="handleServerUrlBlur"
                >
                  <template #prefix>
                    <Server :size="15" aria-hidden="true" />
                  </template>
                </FlInput>
                <datalist id="login-server-url-history">
                  <option
                    v-for="url in serverUrlHistory"
                    :key="url"
                    :value="url"
                  />
                </datalist>
              </div>

              <FlButton
                variant="secondary"
                size="md"
                class="login-view__server-test-btn"
                :loading="testingServer"
                :disabled="submitting"
                @click="handleTestServer"
              >
                <PlugZap v-if="!testingServer" :size="14" aria-hidden="true" />
                <span>
                  {{
                    testingServer
                      ? t('login.serverTesting')
                      : t('login.serverTestAction')
                  }}
                </span>
              </FlButton>
            </div>

            <Transition name="fl-fade-slide">
              <FlAlert v-if="showMixedContentWarning" variant="info">
                {{ t('login.mixedContentWarning') }}
              </FlAlert>
            </Transition>

            <Transition name="fl-fade-slide">
              <FlAlert v-if="serverTestResult" variant="success">
                {{
                  t('login.serverTestSuccess', {
                    instanceId: serverTestResult.instanceId,
                    latencyMs: serverTestResult.latencyMs,
                  })
                }}
              </FlAlert>
            </Transition>

            <Transition name="fl-fade-slide">
              <FlAlert v-if="serverTestError" variant="error">
                {{ serverTestError }}
              </FlAlert>
            </Transition>
          </section>
        </div>
      </FlCard>

      <InitialSetupHint />
    </div>
  </AuthLayout>
</template>

<style scoped>
.login-view__stack {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.login-view__heading {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.login-view__title {
  font-size: 1.375rem;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.login-view__subtitle {
  font-size: 0.84375rem;
  line-height: 1.5;
  color: var(--fl-fg-secondary);
}

.login-view__body {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.login-view__server-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.login-view__server-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
}

.login-view__server-label {
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.login-view__server-reset {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
  cursor: pointer;
  transition: color var(--fl-transition-fast);
}

.login-view__server-reset:hover:not(:disabled) {
  color: var(--fl-fg-primary);
}

.login-view__server-reset:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.login-view__server-row {
  display: flex;
  align-items: flex-start;
  gap: var(--fl-space-2);
}

.login-view__server-input {
  flex: 1 1 auto;
  min-width: 0;
}

.login-view__server-test-btn {
  height: 2.125rem;
  flex-shrink: 0;
}

.login-view__divider {
  height: 1px;
  background-color: var(--fl-border-subtle);
}
</style>
