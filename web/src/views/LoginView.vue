<script setup lang="ts">
/**
 * 登录路由视图：负责协调管理员登录请求；
 * 登录成功后依据实例引导阶段自动进入控制台面板或首次引导向导。
 */

import {onUnmounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import type {LoginRequest} from '@/api/auth/types';
import {ApiRequestError} from '@/api/common/httpClient';
import InitialSetupHint from '@/components/auth/InitialSetupHint.vue';
import LoginForm from '@/components/auth/LoginForm.vue';
import FlAlert from '@/components/base/FlAlert.vue';
import FlCard from '@/components/base/FlCard.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import AuthLayout from '@/layouts/AuthLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {isInitialized, loginNotice, signIn, setLoginNotice} = useAuthSession();

const submitting = ref<boolean>(false);
const errorMessage = ref<string | null>(null);

function clearError(): void {
  errorMessage.value = null;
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

/** 提交管理员凭据并拉取当前实例引导状态，随后跳转至引导向导或控制台面板。 */
async function handleLoginSubmit(credentials: LoginRequest): Promise<void> {
  if (submitting.value) {
    return;
  }

  submitting.value = true;
  errorMessage.value = null;

  try {
    await signIn(credentials);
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
  font-size: 22px;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.login-view__subtitle {
  font-size: 13.5px;
  line-height: 1.5;
  color: var(--fl-fg-secondary);
}

.login-view__body {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}
</style>
