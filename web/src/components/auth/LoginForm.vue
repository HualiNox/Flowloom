<script setup lang="ts">
/**
 * 可复用管理员登录表单组件。
 * 仅负责表单输入状态、客户端非空校验与密码显隐切换；
 * 具体的登录请求与路由跳转由上层视图负责，保证组件可复用性。
 */

import {ArrowRight, Eye, EyeOff, KeyRound, User} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {LoginRequest} from '@/api/auth/types';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';

interface LoginFormProps {
  /** 是否处于登录提交中（由父视图控制）。 */
  loading?: boolean;
  /** 服务端返回的认证或网络错误信息。 */
  errorMessage?: string | null;
  /** 用户名初始值（默认留空，不预填敏感凭据）。 */
  initialUsername?: string;
}

const props = withDefaults(defineProps<LoginFormProps>(), {
  loading: false,
  errorMessage: null,
  initialUsername: '',
});

const emit = defineEmits<{
  /** 校验通过后向上层视图派发登录凭据。 */
  submit: [payload: LoginRequest];
  /** 用户重新编辑输入时通知上层清空旧错误提示。 */
  clearError: [];
}>();

const {t} = useI18n();

const username = ref<string>(props.initialUsername);
const password = ref<string>('');
const showPassword = ref<boolean>(false);
/** 仅在尝试提交后激活空值校验提示，避免初次打开页面即满屏报错。 */
const touched = ref<{username: boolean; password: boolean}>({
  username: false,
  password: false,
});

const usernameError = computed(() => {
  if (!touched.value.username) {
    return undefined;
  }
  return username.value.trim().length === 0
    ? t('login.usernameRequired')
    : undefined;
});

const passwordError = computed(() => {
  if (!touched.value.password) {
    return undefined;
  }
  return password.value.length === 0 ? t('login.passwordRequired') : undefined;
});

// 任意字段重新输入时自动清除上一次提交遗留的服务端错误条
watch([username, password], () => {
  if (props.errorMessage) {
    emit('clearError');
  }
});

function togglePasswordVisibility(): void {
  showPassword.value = !showPassword.value;
}

function handleSubmit(): void {
  touched.value.username = true;
  touched.value.password = true;

  // 用户名去除首尾空白以对齐后端 UserService 校验规则，密码保留原始字符
  const normalizedUsername = username.value.trim();
  if (!normalizedUsername || !password.value) {
    return;
  }

  emit('submit', {
    username: normalizedUsername,
    password: password.value,
  });
}
</script>

<template>
  <form class="login-form" novalidate @submit.prevent="handleSubmit">
    <Transition name="fl-fade-slide">
      <FlAlert v-if="props.errorMessage" variant="error">
        {{ props.errorMessage }}
      </FlAlert>
    </Transition>

    <div class="login-form__fields">
      <FlInput
        v-model="username"
        name="username"
        type="text"
        autocomplete="username"
        :label="t('login.usernameLabel')"
        :placeholder="t('login.usernamePlaceholder')"
        :error="usernameError"
        :disabled="props.loading"
        required
      >
        <template #prefix>
          <User :size="15" aria-hidden="true" />
        </template>
      </FlInput>

      <FlInput
        v-model="password"
        name="password"
        :type="showPassword ? 'text' : 'password'"
        autocomplete="current-password"
        :label="t('login.passwordLabel')"
        :placeholder="t('login.passwordPlaceholder')"
        :error="passwordError"
        :disabled="props.loading"
        required
      >
        <template #prefix>
          <KeyRound :size="15" aria-hidden="true" />
        </template>
        <template #suffix>
          <button
            type="button"
            class="login-form__visibility-btn"
            :aria-label="
              showPassword ? t('login.hidePassword') : t('login.showPassword')
            "
            :title="
              showPassword ? t('login.hidePassword') : t('login.showPassword')
            "
            :disabled="props.loading"
            @click="togglePasswordVisibility"
          >
            <EyeOff v-if="showPassword" :size="16" aria-hidden="true" />
            <Eye v-else :size="16" aria-hidden="true" />
          </button>
        </template>
      </FlInput>
    </div>

    <FlButton
      type="submit"
      variant="primary"
      size="lg"
      block
      :loading="props.loading"
    >
      <span>
        {{ props.loading ? t('login.submitting') : t('login.submit') }}
      </span>
      <ArrowRight v-if="!props.loading" :size="16" aria-hidden="true" />
    </FlButton>
  </form>
</template>

<style scoped>
.login-form {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.login-form__fields {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.login-form__visibility-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 1.75rem;
  border-radius: var(--fl-radius-sm);
  color: var(--fl-fg-muted);
  cursor: pointer;
  transition:
    color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.login-form__visibility-btn:hover:not(:disabled) {
  color: var(--fl-fg-primary);
  background-color: var(--fl-bg-hover);
}

.login-form__visibility-btn:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}
</style>
