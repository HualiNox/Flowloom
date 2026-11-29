<script setup lang="ts">
/**
 * 实例访问 URL 可达性探测结果提示组件。
 * 复用 FlAlert 展示探测成功（含规范化 URL 与耗时）或失败原因。
 */

import {useI18n} from 'vue-i18n';
import type {InstanceTestResponse} from '@/api/bootstrap/bootstrapApi';
import FlAlert from '@/components/base/FlAlert.vue';

interface InstanceTestResultProps {
  /** Core `/api/v1/bootstrap/instance/test` 返回的可达性探测结果。 */
  result: InstanceTestResponse;
}

const props = defineProps<InstanceTestResultProps>();
const {t} = useI18n();
</script>

<template>
  <FlAlert
    v-if="props.result.reachable"
    variant="success"
    :title="t('bootstrap.instance.test.passedTitle')"
  >
    {{
      t('bootstrap.instance.test.passedSummary', {
        url: props.result.normalizedUrl,
        latencyMs: props.result.latencyMs,
      })
    }}
  </FlAlert>

  <FlAlert
    v-else
    variant="error"
    :title="t('bootstrap.instance.test.failedTitle')"
  >
    {{ props.result.message || t('bootstrap.instance.testError') }}
  </FlAlert>
</template>
