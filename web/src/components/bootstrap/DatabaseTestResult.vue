<script setup lang="ts">
/**
 * 数据库连接测试结果提示组件。
 * - PostgreSQL：复用 FlAlert 展示版本号、待迁移数量与三阶段预检状态；
 * - SQLite：与实例访问地址检测保持一致，复用 FlAlert 展示通过提示或异常说明。
 */

import {computed} from 'vue';
import {useI18n} from 'vue-i18n';
import {
  DATABASE_CHECK_STATUS,
  type DatabaseCheckStatus,
  type DatabaseTestResponse,
} from '@/api/bootstrap/types';
import FlAlert from '@/components/base/FlAlert.vue';

interface DatabaseTestResultProps {
  /** Core `/api/v1/bootstrap/database/test` 返回的探测结果。 */
  result: DatabaseTestResponse;
}

const props = defineProps<DatabaseTestResultProps>();
const {t} = useI18n();

const sqliteDetails = computed(() => props.result.sqlite ?? null);

const sqlitePassedSummary = computed<string>(() => {
  if (sqliteDetails.value?.exists) {
    return t('bootstrap.database.test.sqlitePassedExistingSummary');
  }
  return t('bootstrap.database.test.sqlitePassedMissingSummary');
});

const sqliteErrorMessage = computed<string>(() => {
  const sqlite = sqliteDetails.value;
  if (sqlite && !sqlite.writable) {
    return t('bootstrap.database.test.sqlitePermissionDeniedSummary');
  }
  if (sqlite?.hasExistingData === true) {
    return t('bootstrap.database.test.sqliteHasExistingDataSummary');
  }
  return props.result.failureMessage || t('bootstrap.database.testError');
});

const summaryText = computed<string>(() => {
  if (!props.result.success) {
    return props.result.failureMessage || t('bootstrap.database.testError');
  }
  return t('bootstrap.database.test.passedSummary', {
    version: props.result.databaseVersion || '-',
    pendingMigrations: props.result.pendingMigrations ?? 0,
  });
});

function statusClass(status: DatabaseCheckStatus): string {
  switch (status) {
    case DATABASE_CHECK_STATUS.PASSED:
      return 'db-test-checks__status--passed';
    case DATABASE_CHECK_STATUS.FAILED:
      return 'db-test-checks__status--failed';
    case DATABASE_CHECK_STATUS.SKIPPED:
      return 'db-test-checks__status--skipped';
  }
}
</script>

<template>
  <template v-if="sqliteDetails">
    <FlAlert
      v-if="props.result.success"
      variant="success"
      :title="t('bootstrap.database.test.sqlitePassedTitle')"
    >
      {{ sqlitePassedSummary }}
    </FlAlert>

    <FlAlert
      v-else
      variant="error"
      :title="t('bootstrap.database.test.sqliteFailedTitle')"
    >
      {{ sqliteErrorMessage }}
    </FlAlert>
  </template>

  <FlAlert
    v-else
    :variant="props.result.success ? 'success' : 'error'"
    :title="
      props.result.success
        ? t('bootstrap.database.test.passedTitle')
        : t('bootstrap.database.test.failedTitle')
    "
  >
    <p class="db-test-summary">{{ summaryText }}</p>

    <ul v-if="props.result.checks.length > 0" class="db-test-checks">
      <li
        v-for="item in props.result.checks"
        :key="item.stage"
        class="db-test-checks__item"
      >
        <span class="db-test-checks__stage">
          {{ t(`bootstrap.database.test.stages.${item.stage}`) }}
        </span>
        <span :class="['db-test-checks__status', statusClass(item.status)]">
          {{ t(`bootstrap.database.test.status.${item.status}`) }}
        </span>
      </li>
    </ul>
  </FlAlert>
</template>

<style scoped>
.db-test-summary {
  margin: 0;
}

.db-test-checks {
  display: flex;
  flex-wrap: wrap;
  gap: 6px var(--fl-space-3);
  margin-top: var(--fl-space-2);
  padding: 0;
  list-style: none;
}

.db-test-checks__item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.75rem;
}

.db-test-checks__stage {
  color: inherit;
  opacity: 0.85;
}

.db-test-checks__status {
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  font-size: 0.6875rem;
  font-weight: 500;
}

.db-test-checks__status--passed {
  color: var(--fl-fg-primary);
  background-color: var(--fl-bg-muted);
}

.db-test-checks__status--skipped {
  color: var(--fl-fg-muted);
}

.db-test-checks__status--failed {
  color: var(--fl-fg-error);
  border-color: var(--fl-border-error);
}
</style>
