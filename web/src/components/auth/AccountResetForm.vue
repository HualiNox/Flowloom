<script setup lang="ts">
/**
 * 管理员账号重置表单组件。
 * 对齐 Core UserService 规则校验用户名、当前密码、新密码与确认密码，
 * 校验通过后向父视图派发 `/api/v1/auth/account/reset` 提交请求。
 */

import {ArrowRight, Eye, EyeOff, KeyRound, Lock, User} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {ResetAdminAccountRequest} from '@/api/auth/types';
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

interface AccountResetFormProps {
  /** 从 Core 读取的当前管理员用户名，用于在用户尚未手改前预填表单。 */
  initialUsername?: string;
  /** 是否处于提交重置请求中。 */
  loading?: boolean;
  /** 服务端返回的校验或重置失败错误提示。 */
  errorMessage?: string | null;
}

const props = withDefaults(defineProps<AccountResetFormProps>(), {
  initialUsername: '',
  loading: false,
  errorMessage: null,
});

const emit = defineEmits<{
  /** 校验通过后向上层视图派发管理员凭据重置请求。 */
  submit: [payload: ResetAdminAccountRequest];
  /** 任意字段修改时通知上层清空旧错误提示。 */
  clearError: [];
}>();

const {t} = useI18n();

const username = ref<string>('');
const usernameDirty = ref<boolean>(false);
const oldPassword = ref<string>('');
const newPassword = ref<string>('');
const confirmPassword = ref<string>('');
const showOldPassword = ref<boolean>(false);
const showNewPassword = ref<boolean>(false);
const showConfirmPassword = ref<boolean>(false);
const submitted = ref<boolean>(false);

watch(
  () => props.initialUsername,
  (next) => {
    if (!usernameDirty.value && next) {
      username.value = next;
    }
  },
  {immediate: true},
);

const usernameError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  const trimmed = username.value.trim();
  if (!trimmed) {
    return t('settings.account.usernameRequired');
  }
  if (hasControlChar(trimmed)) {
    return t('settings.account.usernameInvalid');
  }
  if (
    trimmed.length < MIN_USERNAME_LENGTH ||
    trimmed.length > MAX_USERNAME_LENGTH
  ) {
    return t('settings.account.usernameLength', {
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
    ? t('settings.account.oldPasswordRequired')
    : undefined;
});

const newPasswordError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  if (!newPassword.value) {
    return t('settings.account.newPasswordRequired');
  }
  if (
    newPassword.value.length < MIN_PASSWORD_LENGTH ||
    newPassword.value.length > MAX_PASSWORD_LENGTH
  ) {
    return t('settings.account.passwordLength', {
      min: MIN_PASSWORD_LENGTH,
      max: MAX_PASSWORD_LENGTH,
    });
  }
  if (oldPassword.value && newPassword.value === oldPassword.value) {
    return t('settings.account.passwordUnchanged');
  }
  return undefined;
});

const confirmPasswordError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  if (!confirmPassword.value) {
    return t('settings.account.confirmPasswordRequired');
  }
  if (confirmPassword.value !== newPassword.value) {
    return t('settings.account.passwordsDoNotMatch');
  }
  return undefined;
});

watch([username, oldPassword, newPassword, confirmPassword], () => {
  if (props.errorMessage) {
    emit('clearError');
  }
});

function handleUsernameInput(): void {
  usernameDirty.value = true;
}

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
  <form class="account-reset-form" novalidate @submit.prevent="handleSubmit">
    <Transition name="fl-fade-slide">
      <FlAlert v-if="props.errorMessage" variant="error">
        {{ props.errorMessage }}
      </FlAlert>
    </Transition>

    <div class="account-reset-form__fields">
      <FlInput
        v-model="username"
        name="adminUsername"
        type="text"
        autocomplete="username"
        :label="t('settings.account.usernameLabel')"
        :placeholder="t('settings.account.usernamePlaceholder')"
        :error="usernameError"
        :disabled="props.loading"
        required
        @update:model-value="handleUsernameInput"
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
        :label="t('settings.account.oldPasswordLabel')"
        :placeholder="t('settings.account.oldPasswordPlaceholder')"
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
            class="account-reset-form__visibility-btn"
            :aria-label="
              showOldPassword
                ? t('settings.account.hidePassword')
                : t('settings.account.showPassword')
            "
            :title="
              showOldPassword
                ? t('settings.account.hidePassword')
                : t('settings.account.showPassword')
            "
            :disabled="props.loading"
            @click="showOldPassword = !showOldPassword"
          >
            <EyeOff v-if="showOldPassword" :size="16" aria-hidden="true" />
            <Eye v-else :size="16" aria-hidden="true" />
          </button>
        </template>
      </FlInput>

      <div class="account-reset-form__password-grid">
        <FlInput
          v-model="newPassword"
          name="newPassword"
          :type="showNewPassword ? 'text' : 'password'"
          autocomplete="new-password"
          :label="t('settings.account.newPasswordLabel')"
          :placeholder="t('settings.account.newPasswordPlaceholder')"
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
              class="account-reset-form__visibility-btn"
              :aria-label="
                showNewPassword
                  ? t('settings.account.hidePassword')
                  : t('settings.account.showPassword')
              "
              :title="
                showNewPassword
                  ? t('settings.account.hidePassword')
                  : t('settings.account.showPassword')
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
          :label="t('settings.account.confirmPasswordLabel')"
          :placeholder="t('settings.account.confirmPasswordPlaceholder')"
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
              class="account-reset-form__visibility-btn"
              :aria-label="
                showConfirmPassword
                  ? t('settings.account.hidePassword')
                  : t('settings.account.showPassword')
              "
              :title="
                showConfirmPassword
                  ? t('settings.account.hidePassword')
                  : t('settings.account.showPassword')
              "
              :disabled="props.loading"
              @click="showConfirmPassword = !showConfirmPassword"
            >
              <EyeOff
                v-if="showConfirmPassword"
                :size="16"
                aria-hidden="true"
              />
              <Eye v-else :size="16" aria-hidden="true" />
            </button>
          </template>
        </FlInput>
      </div>
    </div>

    <FlAlert variant="info">
      {{ t('settings.account.sessionNotice') }}
    </FlAlert>

    <div class="account-reset-form__actions">
      <FlButton
        type="submit"
        variant="primary"
        size="md"
        :loading="props.loading"
      >
        <span>
          {{
            props.loading
              ? t('settings.account.submitting')
              : t('settings.account.submit')
          }}
        </span>
        <ArrowRight v-if="!props.loading" :size="15" aria-hidden="true" />
      </FlButton>
    </div>
  </form>
</template>

<style scoped>
.account-reset-form {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.account-reset-form__fields {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.account-reset-form__password-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--fl-space-4);
}

.account-reset-form__visibility-btn {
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

.account-reset-form__visibility-btn:hover:not(:disabled) {
  color: var(--fl-fg-primary);
  background-color: var(--fl-bg-hover);
}

.account-reset-form__visibility-btn:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}

.account-reset-form__actions {
  display: flex;
  justify-content: flex-end;
}

@media (max-width: 640px) {
  .account-reset-form__password-grid {
    grid-template-columns: 1fr;
  }

  .account-reset-form__actions :deep(.fl-button) {
    width: 100%;
  }
}
</style>
