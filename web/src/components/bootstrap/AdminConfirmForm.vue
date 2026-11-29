<script setup lang="ts">
/**
 * 可复用管理员凭据重置与引导确认表单组件。
 * 对齐 Core UserService 规则校验新用户名、当前密码与新密码确认，
 * 校验通过后由上层视图提交 `/api/v1/bootstrap/confirm`。
 */

import {ArrowRight, Eye, EyeOff, KeyRound, Lock, User} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {AdminAccountRequest} from '@/api/bootstrap/bootstrapApi';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';

const MIN_USERNAME_LENGTH = 3;
const MAX_USERNAME_LENGTH = 32;
const MIN_PASSWORD_LENGTH = 6;
const MAX_PASSWORD_LENGTH = 128;

function hasControlChar(value: string): boolean {
  return [...value].some((char) => {
    const code = char.charCodeAt(0);
    return code < 32 || code === 127;
  });
}

interface AdminConfirmFormProps {
  /** 是否处于确认提交中。 */
  loading?: boolean;
  /** 服务端返回的校验或确认失败错误提示。 */
  errorMessage?: string | null;
}

const props = withDefaults(defineProps<AdminConfirmFormProps>(), {
  loading: false,
  errorMessage: null,
});

const emit = defineEmits<{
  /** 校验通过后向上层视图派发管理员重置与引导确认请求。 */
  submit: [payload: AdminAccountRequest];
  /** 任意字段修改时通知上层清空旧错误提示。 */
  clearError: [];
}>();

const {t} = useI18n();

const username = ref<string>('');
const oldPassword = ref<string>('');
const newPassword = ref<string>('');
const confirmPassword = ref<string>('');
const showOldPassword = ref<boolean>(false);
const showNewPassword = ref<boolean>(false);
const showConfirmPassword = ref<boolean>(false);
const submitted = ref<boolean>(false);

const usernameError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  const trimmed = username.value.trim();
  if (!trimmed) {
    return t('bootstrap.confirm.usernameRequired');
  }
  if (hasControlChar(trimmed)) {
    return t('bootstrap.confirm.usernameInvalid');
  }
  if (
    trimmed.length < MIN_USERNAME_LENGTH ||
    trimmed.length > MAX_USERNAME_LENGTH
  ) {
    return t('bootstrap.confirm.usernameLength', {
      min: MIN_USERNAME_LENGTH,
      max: MAX_USERNAME_LENGTH,
    });
  }
  return undefined;
});

const oldPasswordError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  return oldPassword.value.length === 0
    ? t('bootstrap.confirm.oldPasswordRequired')
    : undefined;
});

const newPasswordError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  if (!newPassword.value) {
    return t('bootstrap.confirm.newPasswordRequired');
  }
  if (
    newPassword.value.length < MIN_PASSWORD_LENGTH ||
    newPassword.value.length > MAX_PASSWORD_LENGTH
  ) {
    return t('bootstrap.confirm.passwordLength', {
      min: MIN_PASSWORD_LENGTH,
      max: MAX_PASSWORD_LENGTH,
    });
  }
  if (oldPassword.value && newPassword.value === oldPassword.value) {
    return t('bootstrap.confirm.passwordUnchanged');
  }
  return undefined;
});

const confirmPasswordError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  if (!confirmPassword.value) {
    return t('bootstrap.confirm.confirmPasswordRequired');
  }
  if (confirmPassword.value !== newPassword.value) {
    return t('bootstrap.confirm.passwordsDoNotMatch');
  }
  return undefined;
});

watch([username, oldPassword, newPassword, confirmPassword], () => {
  if (props.errorMessage) {
    emit('clearError');
  }
});

function handleSubmit(): void {
  submitted.value = true;

  if (
    usernameError.value ||
    oldPasswordError.value ||
    newPasswordError.value ||
    confirmPasswordError.value
  ) {
    return;
  }

  emit('submit', {
    username: username.value.trim(),
    oldPassword: oldPassword.value,
    newPassword: newPassword.value,
    confirmPassword: confirmPassword.value,
  });
}
</script>

<template>
  <form class="confirm-form" novalidate @submit.prevent="handleSubmit">
    <Transition name="fl-fade-slide">
      <FlAlert v-if="props.errorMessage" variant="error">
        {{ props.errorMessage }}
      </FlAlert>
    </Transition>

    <div class="confirm-form__fields">
      <FlInput
        v-model="username"
        name="adminUsername"
        type="text"
        autocomplete="username"
        :label="t('bootstrap.confirm.usernameLabel')"
        :placeholder="t('bootstrap.confirm.usernamePlaceholder')"
        :error="usernameError"
        :disabled="props.loading"
        required
      >
        <template #prefix>
          <User :size="15" aria-hidden="true" />
        </template>
      </FlInput>

      <FlInput
        v-model="oldPassword"
        name="oldPassword"
        :type="showOldPassword ? 'text' : 'password'"
        autocomplete="current-password"
        :label="t('bootstrap.confirm.oldPasswordLabel')"
        :placeholder="t('bootstrap.confirm.oldPasswordPlaceholder')"
        :error="oldPasswordError"
        :disabled="props.loading"
        required
      >
        <template #prefix>
          <KeyRound :size="15" aria-hidden="true" />
        </template>
        <template #suffix>
          <button
            type="button"
            class="confirm-form__visibility-btn"
            :aria-label="
              showOldPassword
                ? t('bootstrap.confirm.hidePassword')
                : t('bootstrap.confirm.showPassword')
            "
            :title="
              showOldPassword
                ? t('bootstrap.confirm.hidePassword')
                : t('bootstrap.confirm.showPassword')
            "
            :disabled="props.loading"
            @click="showOldPassword = !showOldPassword"
          >
            <EyeOff v-if="showOldPassword" :size="16" aria-hidden="true" />
            <Eye v-else :size="16" aria-hidden="true" />
          </button>
        </template>
      </FlInput>

      <FlInput
        v-model="newPassword"
        name="newPassword"
        :type="showNewPassword ? 'text' : 'password'"
        autocomplete="new-password"
        :label="t('bootstrap.confirm.newPasswordLabel')"
        :placeholder="t('bootstrap.confirm.newPasswordPlaceholder')"
        :error="newPasswordError"
        :disabled="props.loading"
        required
      >
        <template #prefix>
          <Lock :size="15" aria-hidden="true" />
        </template>
        <template #suffix>
          <button
            type="button"
            class="confirm-form__visibility-btn"
            :aria-label="
              showNewPassword
                ? t('bootstrap.confirm.hidePassword')
                : t('bootstrap.confirm.showPassword')
            "
            :title="
              showNewPassword
                ? t('bootstrap.confirm.hidePassword')
                : t('bootstrap.confirm.showPassword')
            "
            :disabled="props.loading"
            @click="showNewPassword = !showNewPassword"
          >
            <EyeOff v-if="showNewPassword" :size="16" aria-hidden="true" />
            <Eye v-else :size="16" aria-hidden="true" />
          </button>
        </template>
      </FlInput>

      <FlInput
        v-model="confirmPassword"
        name="confirmPassword"
        :type="showConfirmPassword ? 'text' : 'password'"
        autocomplete="new-password"
        :label="t('bootstrap.confirm.confirmPasswordLabel')"
        :placeholder="t('bootstrap.confirm.confirmPasswordPlaceholder')"
        :error="confirmPasswordError"
        :disabled="props.loading"
        required
      >
        <template #prefix>
          <Lock :size="15" aria-hidden="true" />
        </template>
        <template #suffix>
          <button
            type="button"
            class="confirm-form__visibility-btn"
            :aria-label="
              showConfirmPassword
                ? t('bootstrap.confirm.hidePassword')
                : t('bootstrap.confirm.showPassword')
            "
            :title="
              showConfirmPassword
                ? t('bootstrap.confirm.hidePassword')
                : t('bootstrap.confirm.showPassword')
            "
            :disabled="props.loading"
            @click="showConfirmPassword = !showConfirmPassword"
          >
            <EyeOff v-if="showConfirmPassword" :size="16" aria-hidden="true" />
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
        {{
          props.loading
            ? t('bootstrap.confirm.submitting')
            : t('bootstrap.confirm.submit')
        }}
      </span>
      <ArrowRight v-if="!props.loading" :size="16" aria-hidden="true" />
    </FlButton>
  </form>
</template>

<style scoped>
.confirm-form {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.confirm-form__fields {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.confirm-form__visibility-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: var(--fl-radius-sm);
  color: var(--fl-fg-muted);
  cursor: pointer;
  transition:
    color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.confirm-form__visibility-btn:hover:not(:disabled) {
  color: var(--fl-fg-primary);
  background-color: var(--fl-bg-hover);
}

.confirm-form__visibility-btn:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}
</style>
