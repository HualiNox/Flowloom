<script setup lang="ts">
/**
 * 数据库连接测试结果提示组件。
 * 复用 FlAlert 保持与表单错误提示一致的极简视觉风格：
 * 通过时展示简洁的校验通过提示，失败时直接透传 Core 返回的错误原因。
 */

import {useI18n} from 'vue-i18n';
import type {DatabaseTestResponse} from '@/api/bootstrap/bootstrapApi';
import FlAlert from '@/components/base/FlAlert.vue';

interface DatabaseTestResultProps {
  /** Core `/api/v1/bootstrap/database/test` 返回的探测结果。 */
  result: DatabaseTestResponse;
}

const props = defineProps<DatabaseTestResultProps>();
const {t} = useI18n();
</script>

<template>
  <FlAlert
    v-if="props.result.success"
    variant="success"
    :title="t('bootstrap.database.test.passedTitle')"
  >
    {{ t('bootstrap.database.test.passedSummary') }}
  </FlAlert>

  <FlAlert
    v-else
    variant="error"
    :title="t('bootstrap.database.test.failedTitle')"
  >
    {{ props.result.failureMessage || t('bootstrap.database.testError') }}
  </FlAlert>
</template>
