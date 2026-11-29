<script setup lang="ts">
/**
 * 可复用实例访问 URL 配置表单组件。
 * 依据 Core InstanceUrlSupport 规则执行客户端格式校验，
 * 并支持草稿回显、默认填充当前 API 基础地址、可达性测试与保存草稿动作派发。
 */

import {ArrowRight, Link2, PlugZap} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {
  InstanceConfigRequest,
  InstanceDraftSummary,
} from '@/api/bootstrap/bootstrapApi';
import {getApiBaseUrl} from '@/api/common/httpClient';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';

const FORBIDDEN_API_SUFFIXES = ['/api/v1/instance/ping', '/api/v1', '/api'];

interface InstanceConfigFormProps {
  /** 已保存草稿的实例摘要，用于回显 URL。 */
  initialSummary?: InstanceDraftSummary | null;
  /** 是否处于保存配置提交中。 */
  loading?: boolean;
  /** 是否处于可达性测试中。 */
  testing?: boolean;
  /** 服务端返回的格式校验、不可达或阶段冲突错误消息。 */
  errorMessage?: string | null;
}

const props = withDefaults(defineProps<InstanceConfigFormProps>(), {
  initialSummary: null,
  loading: false,
  testing: false,
  errorMessage: null,
});

const emit = defineEmits<{
  /** 校验通过后向上层视图派发保存实例 URL 草稿请求。 */
  submit: [payload: InstanceConfigRequest];
  /** 校验通过后向上层视图派发可达性探测请求。 */
  test: [payload: InstanceConfigRequest];
  /** 输入变动时通知上层清空旧错误或探测结果。 */
  clearError: [];
}>();

const {t} = useI18n();

const url = ref<string>('');
const submitted = ref<boolean>(false);

const isBusy = computed<boolean>(() => props.loading || props.testing);

/** 对齐 Core InstanceUrlSupport.normalizeAndValidate 的客户端基础格式校验。 */
const urlError = computed<string | undefined>(() => {
  if (!submitted.value) {
    return undefined;
  }

  const trimmed = url.value.trim();
  if (!trimmed) {
    return t('bootstrap.instance.urlRequired');
  }

  const hasWhitespaceOrControl = [...trimmed].some((char) => {
    const code = char.charCodeAt(0);
    return /\s/.test(char) || code < 32 || code === 127;
  });
  if (hasWhitespaceOrControl) {
    return t('bootstrap.instance.urlInvalid');
  }

  if (trimmed.includes('?') || trimmed.includes('#')) {
    return t('bootstrap.instance.urlNoQueryOrFragment');
  }

  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return t('bootstrap.instance.urlInvalid');
  }

  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return t('bootstrap.instance.urlInvalidScheme');
  }

  if (
    parsed.username ||
    parsed.password ||
    /^https?:\/\/[^/?#]*@/i.test(trimmed)
  ) {
    return t('bootstrap.instance.urlNoCredentials');
  }

  if (!parsed.hostname) {
    return t('bootstrap.instance.urlInvalid');
  }

  const normalizedPath = parsed.pathname.replace(/\/+$/, '').toLowerCase();
  if (
    FORBIDDEN_API_SUFFIXES.some((suffix) => normalizedPath.endsWith(suffix))
  ) {
    return t('bootstrap.instance.urlNoApiSuffix');
  }

  return undefined;
});

watch(
  () => props.initialSummary,
  (summary) => {
    if (summary) {
      url.value = summary.url;
      submitted.value = false;
      return;
    }
    if (!url.value) {
      url.value = getApiBaseUrl();
    }
  },
  {immediate: true},
);

watch(url, () => {
  emit('clearError');
});

function buildValidatedPayload(): InstanceConfigRequest | null {
  submitted.value = true;
  if (urlError.value) {
    return null;
  }
  return {
    url: url.value.trim(),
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
  <form class="instance-form" novalidate @submit.prevent="handleSubmit">
    <Transition name="fl-fade-slide">
      <FlAlert v-if="props.errorMessage" variant="error">
        {{ props.errorMessage }}
      </FlAlert>
    </Transition>

    <div class="instance-form__fields">
      <FlInput
        v-model="url"
        name="instanceUrl"
        type="url"
        autocomplete="url"
        :label="t('bootstrap.instance.urlLabel')"
        :placeholder="t('bootstrap.instance.urlPlaceholder')"
        :error="urlError"
        :disabled="isBusy"
        required
      >
        <template #prefix>
          <Link2 :size="15" aria-hidden="true" />
        </template>
      </FlInput>
    </div>

    <div class="instance-form__actions">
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
              ? t('bootstrap.instance.testing')
              : t('bootstrap.instance.testAction')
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
              ? t('bootstrap.instance.saving')
              : props.initialSummary
                ? t('bootstrap.instance.updateSubmit')
                : t('bootstrap.instance.submit')
          }}
        </span>
        <ArrowRight v-if="!props.loading" :size="16" aria-hidden="true" />
      </FlButton>
    </div>
  </form>
</template>

<style scoped>
.instance-form {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.instance-form__fields {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.instance-form__actions {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: var(--fl-space-3);
}

@media (max-width: 560px) {
  .instance-form__actions {
    grid-template-columns: 1fr;
  }
}
</style>
