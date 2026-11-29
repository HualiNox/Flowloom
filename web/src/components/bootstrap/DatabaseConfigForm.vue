<script setup lang="ts">
/**
 * 可复用数据库引导配置表单组件。
 * 负责依据 Core 返回的受支持数据库目录联动填充默认端口、Schema 与 SSL 模式，
 * 回填已保存草稿摘要（含后端返回的占位密码），并按 DatabaseSupport 规则校验；
 * 测试与保存动作交由上层视图处理。
 */

import {
  ArrowRight,
  Database,
  Eye,
  EyeOff,
  Globe,
  KeyRound,
  Layers,
  PlugZap,
  ShieldCheck,
  User,
} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {
  DATABASE_SSL_MODE,
  DATABASE_TYPE,
  type DatabaseConfigRequest,
  type DatabaseDraftSummary,
  type DatabaseSslMode,
  type DatabaseType,
  type SupportedDatabaseDescriptor,
} from '@/api/bootstrap/bootstrapApi';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCheckbox from '@/components/base/FlCheckbox.vue';
import FlInput from '@/components/base/FlInput.vue';
import FlSelect, {type FlSelectOption} from '@/components/base/FlSelect.vue';

// 与 Core DatabaseSupport 保持一致的字符与标识符校验规则
const HOST_FORBIDDEN_CHAR_PATTERN = /[\s/?&#\\@]/;
const DATABASE_NAME_PATTERN = /^[a-zA-Z0-9_.-]{1,63}$/;
const SCHEMA_NAME_PATTERN = /^[a-zA-Z_][a-zA-Z0-9_$-]{0,62}$/;

function isValidHost(value: string): boolean {
  if (!value || HOST_FORBIDDEN_CHAR_PATTERN.test(value)) {
    return false;
  }
  return ![...value].some((char) => {
    const code = char.charCodeAt(0);
    return code < 32 || code === 127;
  });
}

interface DatabaseConfigFormProps {
  /** Core 支持的数据库类型及默认参数目录。 */
  databases: readonly SupportedDatabaseDescriptor[];
  /** 已保存草稿的脱敏摘要，用于回显字段与占位密码。 */
  initialSummary?: DatabaseDraftSummary | null;
  /** 是否处于保存配置提交中。 */
  loading?: boolean;
  /** 是否处于连接测试中。 */
  testing?: boolean;
  /** 服务端返回的校验或阶段冲突错误消息。 */
  errorMessage?: string | null;
}

const props = withDefaults(defineProps<DatabaseConfigFormProps>(), {
  initialSummary: null,
  loading: false,
  testing: false,
  errorMessage: null,
});

const emit = defineEmits<{
  /** 校验通过后向上层视图派发保存配置请求。 */
  submit: [payload: DatabaseConfigRequest];
  /** 校验通过后向上层视图派发连接测试请求。 */
  test: [payload: DatabaseConfigRequest];
  /** 任意字段变动时通知上层清空旧错误或测试结果。 */
  clearError: [];
}>();

const {t} = useI18n();

const type = ref<DatabaseType>(DATABASE_TYPE.POSTGRESQL);
const host = ref<string>('');
const port = ref<string>('');
const database = ref<string>('');
const schema = ref<string>('');
const username = ref<string>('');
const password = ref<string>('');
const sslMode = ref<DatabaseSslMode>(DATABASE_SSL_MODE.PREFER);
const createIfMissing = ref<boolean>(false);
const showPassword = ref<boolean>(false);
const submitted = ref<boolean>(false);

const isBusy = computed<boolean>(() => props.loading || props.testing);

const selectedDescriptor = computed<SupportedDatabaseDescriptor | undefined>(
  () =>
    props.databases.find((item) => item.type === type.value) ??
    props.databases[0],
);

const databaseTypeOptions = computed<readonly FlSelectOption[]>(() =>
  props.databases.map((item) => ({
    value: item.type,
    label: item.displayName,
  })),
);

const sslModeOptions = computed<readonly FlSelectOption[]>(() => {
  const modes = selectedDescriptor.value?.sslModes ?? [];
  return modes.map((mode) => ({
    value: mode,
    label: t(`bootstrap.database.sslModes.${mode}`),
  }));
});

const hostError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  const trimmed = host.value.trim();
  if (!trimmed) {
    return t('bootstrap.database.hostRequired');
  }
  if (!isValidHost(trimmed)) {
    return t('bootstrap.database.hostInvalid');
  }
  return undefined;
});

const portError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  const trimmed = port.value.trim();
  if (!trimmed) {
    return undefined;
  }
  if (!/^\d+$/.test(trimmed)) {
    return t('bootstrap.database.portInvalid');
  }
  const parsed = Number(trimmed);
  if (parsed < 1 || parsed > 65535) {
    return t('bootstrap.database.portInvalid');
  }
  return undefined;
});

const databaseError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  const trimmed = database.value.trim();
  if (!trimmed) {
    return t('bootstrap.database.databaseRequired');
  }
  if (!DATABASE_NAME_PATTERN.test(trimmed)) {
    return t('bootstrap.database.databaseInvalid');
  }
  return undefined;
});

const schemaError = computed<string | undefined>(() => {
  if (!submitted.value || !selectedDescriptor.value?.supportsSchema) {
    return undefined;
  }
  const trimmed = schema.value.trim();
  if (!trimmed) {
    return undefined;
  }
  if (!SCHEMA_NAME_PATTERN.test(trimmed)) {
    return t('bootstrap.database.schemaInvalid');
  }
  return undefined;
});

const usernameError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  return username.value.trim().length === 0
    ? t('bootstrap.database.usernameRequired')
    : undefined;
});

const passwordError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }
  return password.value.length === 0
    ? t('bootstrap.database.passwordRequired')
    : undefined;
});

function resolveDefaultSslMode(
  descriptor: SupportedDatabaseDescriptor | undefined,
): DatabaseSslMode {
  if (!descriptor || descriptor.sslModes.length === 0) {
    return DATABASE_SSL_MODE.PREFER;
  }
  if (descriptor.sslModes.includes(DATABASE_SSL_MODE.PREFER)) {
    return DATABASE_SSL_MODE.PREFER;
  }
  return descriptor.sslModes[0] ?? DATABASE_SSL_MODE.PREFER;
}

/** 同步目录默认值或已有草稿摘要（含占位密码）到表单字段。 */
function syncFormFromProps(): void {
  const summary = props.initialSummary;
  if (summary) {
    type.value = summary.type;
    host.value = summary.host;
    port.value = String(summary.port);
    database.value = summary.database;
    schema.value = summary.schema;
    username.value = summary.username;
    password.value = summary.password ?? '';
    sslMode.value = summary.sslMode;
    createIfMissing.value = summary.createIfMissing;
    showPassword.value = false;
    submitted.value = false;
    return;
  }

  const descriptor =
    props.databases.find((item) => item.type === type.value) ??
    props.databases[0];
  if (descriptor) {
    type.value = descriptor.type;
    if (!port.value) {
      port.value = String(descriptor.defaultPort);
    }
    if (!schema.value && descriptor.defaultSchema) {
      schema.value = descriptor.defaultSchema;
    }
    if (!descriptor.sslModes.includes(sslMode.value)) {
      sslMode.value = resolveDefaultSslMode(descriptor);
    }
    if (!descriptor.supportsCreateIfMissing) {
      createIfMissing.value = false;
    }
  }
}

watch(
  [() => props.databases, () => props.initialSummary],
  () => {
    syncFormFromProps();
  },
  {immediate: true},
);

watch(
  [
    type,
    host,
    port,
    database,
    schema,
    username,
    password,
    sslMode,
    createIfMissing,
  ],
  () => {
    emit('clearError');
  },
);

/** 切换数据库类型时，按新目录元数据联动调整默认端口、Schema、SSL 模式与建库开关。 */
function handleTypeChange(nextValue: string): void {
  const previousDescriptor = selectedDescriptor.value;
  const nextDescriptor = props.databases.find(
    (item) => item.type === nextValue,
  );
  if (!nextDescriptor) {
    return;
  }

  type.value = nextDescriptor.type;

  if (
    !port.value.trim() ||
    (previousDescriptor &&
      port.value.trim() === String(previousDescriptor.defaultPort))
  ) {
    port.value = String(nextDescriptor.defaultPort);
  }

  if (!nextDescriptor.supportsSchema) {
    schema.value = '';
  } else if (
    !schema.value.trim() ||
    (previousDescriptor &&
      schema.value.trim() === (previousDescriptor.defaultSchema ?? ''))
  ) {
    schema.value = nextDescriptor.defaultSchema ?? '';
  }

  if (!nextDescriptor.sslModes.includes(sslMode.value)) {
    sslMode.value = resolveDefaultSslMode(nextDescriptor);
  }

  if (!nextDescriptor.supportsCreateIfMissing) {
    createIfMissing.value = false;
  }
}

function handleSslModeChange(nextValue: string): void {
  const supported = selectedDescriptor.value?.sslModes ?? [];
  const matched = supported.find((mode) => mode === nextValue);
  if (matched) {
    sslMode.value = matched;
  }
}

function togglePasswordVisibility(): void {
  showPassword.value = !showPassword.value;
}

/** 校验当前表单并返回规范化后的请求体；校验失败时返回 null。 */
function buildValidatedPayload(): DatabaseConfigRequest | null {
  submitted.value = true;

  if (
    hostError.value ||
    portError.value ||
    databaseError.value ||
    schemaError.value ||
    usernameError.value ||
    passwordError.value
  ) {
    return null;
  }

  const descriptor = selectedDescriptor.value;
  const trimmedPort = port.value.trim();
  const trimmedSchema = schema.value.trim();

  return {
    type: type.value,
    host: host.value.trim(),
    port: trimmedPort ? Number(trimmedPort) : null,
    database: database.value.trim(),
    schema: descriptor?.supportsSchema ? trimmedSchema || null : null,
    username: username.value.trim(),
    password: password.value,
    sslMode: sslMode.value,
    createIfMissing: descriptor?.supportsCreateIfMissing
      ? createIfMissing.value
      : false,
  };
}

function handleTest(): void {
  const payload = buildValidatedPayload();
  if (payload) {
    emit('test', payload);
  }
}

function handleSubmit(): void {
  const payload = buildValidatedPayload();
  if (payload) {
    emit('submit', payload);
  }
}
</script>

<template>
  <form class="db-form" novalidate @submit.prevent="handleSubmit">
    <Transition name="fl-fade-slide">
      <FlAlert v-if="props.errorMessage" variant="error">
        {{ props.errorMessage }}
      </FlAlert>
    </Transition>

    <div class="db-form__fields">
      <FlSelect
        :model-value="type"
        name="databaseType"
        :options="databaseTypeOptions"
        :label="t('bootstrap.database.typeLabel')"
        :disabled="isBusy || databaseTypeOptions.length <= 1"
        required
        @update:model-value="handleTypeChange"
      >
        <template #prefix>
          <Database :size="15" aria-hidden="true" />
        </template>
      </FlSelect>

      <div class="db-form__row db-form__row--host-port">
        <FlInput
          v-model="host"
          name="host"
          type="text"
          autocomplete="off"
          :label="t('bootstrap.database.hostLabel')"
          :placeholder="t('bootstrap.database.hostPlaceholder')"
          :error="hostError"
          :disabled="isBusy"
          required
        >
          <template #prefix>
            <Globe :size="15" aria-hidden="true" />
          </template>
        </FlInput>

        <FlInput
          v-model="port"
          name="port"
          type="text"
          inputmode="numeric"
          autocomplete="off"
          :label="t('bootstrap.database.portLabel')"
          :placeholder="String(selectedDescriptor?.defaultPort ?? 5432)"
          :error="portError"
          :disabled="isBusy"
        />
      </div>

      <div
        :class="[
          'db-form__row',
          {
            'db-form__row--two-col': Boolean(
              selectedDescriptor?.supportsSchema,
            ),
          },
        ]"
      >
        <FlInput
          v-model="database"
          name="database"
          type="text"
          autocomplete="off"
          :label="t('bootstrap.database.databaseLabel')"
          :placeholder="t('bootstrap.database.databasePlaceholder')"
          :error="databaseError"
          :disabled="isBusy"
          required
        />

        <FlInput
          v-if="selectedDescriptor?.supportsSchema"
          v-model="schema"
          name="schema"
          type="text"
          autocomplete="off"
          :label="t('bootstrap.database.schemaLabel')"
          :placeholder="selectedDescriptor.defaultSchema ?? 'public'"
          :error="schemaError"
          :disabled="isBusy"
        >
          <template #prefix>
            <Layers :size="15" aria-hidden="true" />
          </template>
        </FlInput>
      </div>

      <FlCheckbox
        v-if="selectedDescriptor?.supportsCreateIfMissing"
        v-model="createIfMissing"
        name="createIfMissing"
        :label="t('bootstrap.database.createIfMissingLabel')"
        :disabled="isBusy"
      />

      <FlInput
        v-model="username"
        name="dbUsername"
        type="text"
        autocomplete="off"
        :label="t('bootstrap.database.usernameLabel')"
        :placeholder="t('bootstrap.database.usernamePlaceholder')"
        :error="usernameError"
        :disabled="isBusy"
        required
      >
        <template #prefix>
          <User :size="15" aria-hidden="true" />
        </template>
      </FlInput>

      <FlInput
        v-model="password"
        name="dbPassword"
        :type="showPassword ? 'text' : 'password'"
        autocomplete="new-password"
        :label="t('bootstrap.database.passwordLabel')"
        :placeholder="t('bootstrap.database.passwordPlaceholder')"
        :error="passwordError"
        :disabled="isBusy"
        required
      >
        <template #prefix>
          <KeyRound :size="15" aria-hidden="true" />
        </template>
        <template #suffix>
          <button
            type="button"
            class="db-form__visibility-btn"
            :aria-label="
              showPassword
                ? t('bootstrap.database.hidePassword')
                : t('bootstrap.database.showPassword')
            "
            :title="
              showPassword
                ? t('bootstrap.database.hidePassword')
                : t('bootstrap.database.showPassword')
            "
            :disabled="isBusy"
            @click="togglePasswordVisibility"
          >
            <EyeOff v-if="showPassword" :size="16" aria-hidden="true" />
            <Eye v-else :size="16" aria-hidden="true" />
          </button>
        </template>
      </FlInput>

      <FlSelect
        :model-value="sslMode"
        name="sslMode"
        :options="sslModeOptions"
        :label="t('bootstrap.database.sslModeLabel')"
        :disabled="isBusy || sslModeOptions.length === 0"
        @update:model-value="handleSslModeChange"
      >
        <template #prefix>
          <ShieldCheck :size="15" aria-hidden="true" />
        </template>
      </FlSelect>
    </div>

    <div class="db-form__actions">
      <FlButton
        type="button"
        variant="secondary"
        size="lg"
        block
        :loading="props.testing"
        :disabled="props.loading"
        @click="handleTest"
      >
        <PlugZap v-if="!props.testing" :size="16" aria-hidden="true" />
        <span>
          {{
            props.testing
              ? t('bootstrap.database.testing')
              : t('bootstrap.database.testAction')
          }}
        </span>
      </FlButton>

      <FlButton
        type="submit"
        variant="primary"
        size="lg"
        block
        :loading="props.loading"
        :disabled="props.testing"
      >
        <span>
          {{
            props.loading
              ? t('bootstrap.database.saving')
              : props.initialSummary
                ? t('bootstrap.database.updateSubmit')
                : t('bootstrap.database.submit')
          }}
        </span>
        <ArrowRight v-if="!props.loading" :size="16" aria-hidden="true" />
      </FlButton>
    </div>
  </form>
</template>

<style scoped>
.db-form {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.db-form__fields {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.db-form__row {
  display: grid;
  grid-template-columns: 1fr;
  gap: var(--fl-space-3);
}

.db-form__row--host-port {
  grid-template-columns: minmax(0, 1fr) 128px;
}

.db-form__row--two-col {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.db-form__actions {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: var(--fl-space-3);
}

.db-form__visibility-btn {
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

.db-form__visibility-btn:hover:not(:disabled) {
  color: var(--fl-fg-primary);
  background-color: var(--fl-bg-hover);
}

.db-form__visibility-btn:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}

@media (max-width: 560px) {
  .db-form__row--host-port,
  .db-form__row--two-col,
  .db-form__actions {
    grid-template-columns: 1fr;
  }
}
</style>
