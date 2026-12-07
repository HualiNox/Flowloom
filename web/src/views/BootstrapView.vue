<script setup lang="ts">
/**
 * 实例首次引导与升级补齐路由视图。
 * 按顺序编排各个配置选项卡：当前配置的步骤默认展开，完成后自动收起并展开下一步；
 * 处于 EDITING 阶段且全部前置步骤就绪后开放管理员凭据重置与最终确认步骤，
 * 处于 UPGRADING 阶段时隐藏管理员重置步骤，补齐缺失配置后由后端自动恢复至 INITIALIZED。
 */

import {
  ArrowRight,
  CheckCircle2,
  LoaderCircle,
  LogOut,
  RefreshCw,
} from '@lucide/vue';
import {computed, onMounted, ref} from 'vue';
import {useI18n} from 'vue-i18n';
import {useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {
  confirmBootstrap,
  getSupportedDatabases,
  saveDatabaseDraft,
  saveInstanceDraft,
  testDatabaseConnection,
  testInstanceUrl,
} from '@/api/bootstrap/bootstrapApi';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {
  BOOTSTRAP_PHASE,
  BOOTSTRAP_STEP_ID,
  STEP_STATE,
  type AdminAccountRequest,
  type BootstrapStatusResponse,
  type ConfirmBootstrapResponse,
  type DatabaseConfigRequest,
  type DatabaseDraftSummary,
  type DatabaseTestResponse,
  type InstanceConfigRequest,
  type InstanceDraftSummary,
  type InstanceTestResponse,
  type SetupStepStatus,
  type SupportedDatabaseDescriptor,
} from '@/api/bootstrap/types';
import {ApiRequestError} from '@/api/common/httpClient';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';
import AdminConfirmForm from '@/components/bootstrap/AdminConfirmForm.vue';
import BootstrapStepCard from '@/components/bootstrap/BootstrapStepCard.vue';
import DatabaseConfigForm from '@/components/bootstrap/DatabaseConfigForm.vue';
import DatabaseTestResult from '@/components/bootstrap/DatabaseTestResult.vue';
import InstanceConfigForm from '@/components/bootstrap/InstanceConfigForm.vue';
import InstanceTestResult from '@/components/bootstrap/InstanceTestResult.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import AuthLayout from '@/layouts/AuthLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';

const {t} = useI18n();
const router = useRouter();
const {
  bootstrapStatus,
  isUpgrading,
  applyBootstrapStatus,
  refreshStatus,
  signOut,
  clearLocalSession,
} = useAuthSession();

const databases = ref<readonly SupportedDatabaseDescriptor[]>([]);
const loadingCatalog = ref<boolean>(true);
const loadError = ref<string | null>(null);

const testingDatabase = ref<boolean>(false);
const savingDatabase = ref<boolean>(false);
const databaseError = ref<string | null>(null);
const databaseTestResult = ref<DatabaseTestResponse | null>(null);

const testingInstance = ref<boolean>(false);
const savingInstance = ref<boolean>(false);
const instanceError = ref<string | null>(null);
const instanceTestResult = ref<InstanceTestResponse | null>(null);

const confirming = ref<boolean>(false);
const confirmError = ref<string | null>(null);
const confirmResult = ref<ConfirmBootstrapResponse | null>(null);

const loggingOut = ref<boolean>(false);

/** 根据当前引导状态计算下一个应当展开的步骤 ID。 */
function resolveNextActiveStepId(
  status: BootstrapStatusResponse | null,
): string | null {
  if (!status) {
    return BOOTSTRAP_STEP_ID.DATABASE;
  }
  const orderedSteps = [...status.steps].sort((a, b) => a.order - b.order);
  const nextPending = orderedSteps.find(
    (step) => step.state !== STEP_STATE.COMPLETED,
  );
  if (nextPending) {
    return nextPending.id;
  }
  if (status.phase === BOOTSTRAP_PHASE.UPGRADING) {
    return null;
  }
  return BOOTSTRAP_STEP_ID.CONFIRM;
}

const activeStepId = ref<string | null>(
  resolveNextActiveStepId(bootstrapStatus.value),
);

const isBusy = computed<boolean>(
  () =>
    testingDatabase.value ||
    savingDatabase.value ||
    testingInstance.value ||
    savingInstance.value ||
    confirming.value,
);

const databaseStep = computed<SetupStepStatus | undefined>(() =>
  bootstrapStatus.value?.steps.find(
    (step) => step.id === BOOTSTRAP_STEP_ID.DATABASE,
  ),
);

const isDatabaseCompleted = computed<boolean>(
  () => databaseStep.value?.state === STEP_STATE.COMPLETED,
);

const isDatabaseEditable = computed<boolean>(
  () => databaseStep.value?.editable ?? true,
);

const databaseSummary = computed<DatabaseDraftSummary | null>(() => {
  const summary = databaseStep.value?.summary;
  if (!summary || typeof summary !== 'object') {
    return null;
  }
  return summary as DatabaseDraftSummary;
});

const databaseSummaryText = computed<string | null>(() => {
  const summary = databaseSummary.value;
  if (!summary) {
    return null;
  }
  const descriptor = databases.value.find((item) => item.type === summary.type);
  const displayName = descriptor?.displayName ?? summary.type;
  if (
    (descriptor ? !descriptor.supportsNetwork : !summary.host) ||
    summary.port == null
  ) {
    return `${displayName} · ${summary.database}`;
  }
  return `${displayName} · ${summary.host}:${summary.port} / ${summary.database}`;
});

const instanceStep = computed<SetupStepStatus | undefined>(() =>
  bootstrapStatus.value?.steps.find(
    (step) => step.id === BOOTSTRAP_STEP_ID.INSTANCE,
  ),
);

const isInstanceCompleted = computed<boolean>(
  () => instanceStep.value?.state === STEP_STATE.COMPLETED,
);

const isInstanceEditable = computed<boolean>(
  () => instanceStep.value?.editable ?? true,
);

const instanceSummary = computed<InstanceDraftSummary | null>(() => {
  const summary = instanceStep.value?.summary;
  if (!summary || typeof summary !== 'object') {
    return null;
  }
  return summary as InstanceDraftSummary;
});

const instanceSummaryText = computed<string | null>(
  () => instanceSummary.value?.url ?? null,
);

const canConfirm = computed<boolean>(
  () => bootstrapStatus.value?.canConfirm ?? false,
);

function toggleStep(stepId: string, disabled: boolean): void {
  if (disabled || isBusy.value) {
    return;
  }
  activeStepId.value = activeStepId.value === stepId ? null : stepId;
}

function clearDatabaseFeedback(): void {
  databaseError.value = null;
  databaseTestResult.value = null;
}

function clearInstanceFeedback(): void {
  instanceError.value = null;
  instanceTestResult.value = null;
}

function clearConfirmError(): void {
  confirmError.value = null;
}

function resolveErrorMessage(error: unknown, fallbackKey: string): string {
  if (!(error instanceof ApiRequestError)) {
    return t(fallbackKey);
  }
  if (error.isNetworkError) {
    return t('bootstrap.networkError');
  }
  return error.message || t(fallbackKey);
}

/** 处理会话失效或实例已完成引导时的页面跳转。 */
async function handleSessionOrPhaseRedirect(error: unknown): Promise<boolean> {
  if (!(error instanceof ApiRequestError)) {
    return false;
  }
  if (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    clearLocalSession();
    await router.replace({name: ROUTE_NAMES.LOGIN});
    return true;
  }
  if (
    error.status === 403 &&
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_ALREADY_INITIALIZED
  ) {
    try {
      await refreshStatus();
      await router.replace({name: ROUTE_NAMES.DASHBOARD});
    } catch {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
    }
    return true;
  }
  return false;
}

/** 加载 Core 当前支持的数据库类型及默认配置元数据。 */
async function loadSupportedDatabases(): Promise<void> {
  loadingCatalog.value = true;
  loadError.value = null;

  try {
    const response = await getSupportedDatabases();
    databases.value = response.databases;
  } catch (error) {
    if (await handleSessionOrPhaseRedirect(error)) {
      return;
    }
    loadError.value = resolveErrorMessage(
      error,
      'bootstrap.database.loadError',
    );
  } finally {
    loadingCatalog.value = false;
  }
}

/** 执行数据库连接测试并展示探测结果。 */
async function handleDatabaseTest(
  payload: DatabaseConfigRequest,
): Promise<void> {
  if (isBusy.value) {
    return;
  }

  testingDatabase.value = true;
  databaseError.value = null;
  databaseTestResult.value = null;

  try {
    databaseTestResult.value = await testDatabaseConnection(payload);
  } catch (error) {
    if (await handleSessionOrPhaseRedirect(error)) {
      return;
    }
    databaseError.value = resolveErrorMessage(
      error,
      'bootstrap.database.testError',
    );
  } finally {
    testingDatabase.value = false;
  }
}

/** 保存数据库配置；若升级补齐完成并进入 INITIALIZED，则自动进入控制台面板。 */
async function handleDatabaseSubmit(
  payload: DatabaseConfigRequest,
): Promise<void> {
  if (isBusy.value) {
    return;
  }

  savingDatabase.value = true;
  databaseError.value = null;
  databaseTestResult.value = null;

  try {
    const updatedStatus = await saveDatabaseDraft(payload);
    applyBootstrapStatus(updatedStatus);
    if (updatedStatus.phase === BOOTSTRAP_PHASE.INITIALIZED) {
      await router.replace({name: ROUTE_NAMES.DASHBOARD});
      return;
    }
    activeStepId.value = resolveNextActiveStepId(updatedStatus);
  } catch (error) {
    if (await handleSessionOrPhaseRedirect(error)) {
      return;
    }
    databaseError.value = resolveErrorMessage(
      error,
      'bootstrap.database.saveError',
    );
  } finally {
    savingDatabase.value = false;
  }
}

/** 测试实例对外访问 URL 对当前后端的可达性并展示探测结果。 */
async function handleInstanceTest(
  payload: InstanceConfigRequest,
): Promise<void> {
  if (isBusy.value) {
    return;
  }

  testingInstance.value = true;
  instanceError.value = null;
  instanceTestResult.value = null;

  try {
    instanceTestResult.value = await testInstanceUrl(payload);
  } catch (error) {
    if (await handleSessionOrPhaseRedirect(error)) {
      return;
    }
    instanceError.value = resolveErrorMessage(
      error,
      'bootstrap.instance.testError',
    );
  } finally {
    testingInstance.value = false;
  }
}

/** 保存实例访问 URL；若升级补齐完成并进入 INITIALIZED，则自动进入控制台面板。 */
async function handleInstanceSubmit(
  payload: InstanceConfigRequest,
): Promise<void> {
  if (isBusy.value) {
    return;
  }

  savingInstance.value = true;
  instanceError.value = null;
  instanceTestResult.value = null;

  try {
    const updatedStatus = await saveInstanceDraft(payload);
    applyBootstrapStatus(updatedStatus);
    if (updatedStatus.phase === BOOTSTRAP_PHASE.INITIALIZED) {
      await router.replace({name: ROUTE_NAMES.DASHBOARD});
      return;
    }
    activeStepId.value = resolveNextActiveStepId(updatedStatus);
  } catch (error) {
    if (await handleSessionOrPhaseRedirect(error)) {
      return;
    }
    instanceError.value = resolveErrorMessage(
      error,
      'bootstrap.instance.saveError',
    );
  } finally {
    savingInstance.value = false;
  }
}

/** 提交管理员凭据并确认引导；成功后服务端会话将失效并进入完成引导提示。 */
async function handleConfirmSubmit(
  payload: AdminAccountRequest,
): Promise<void> {
  if (isBusy.value) {
    return;
  }

  confirming.value = true;
  confirmError.value = null;

  try {
    const result = await confirmBootstrap(payload);
    clearLocalSession();
    confirmResult.value = result;
  } catch (error) {
    if (await handleSessionOrPhaseRedirect(error)) {
      return;
    }
    if (
      error instanceof ApiRequestError &&
      error.code === BOOTSTRAP_ERROR_CODE.BOOTSTRAP_INCOMPLETE
    ) {
      try {
        const latest = await refreshStatus();
        activeStepId.value = resolveNextActiveStepId(latest);
      } catch {
        // 保留当前错误提示，不掩盖原始业务错误
      }
    }
    confirmError.value = resolveErrorMessage(
      error,
      'bootstrap.confirm.submitError',
    );
  } finally {
    confirming.value = false;
  }
}

/** 引导完成后前往登录页使用新凭据登录。 */
async function handleGoToLogin(): Promise<void> {
  await router.replace({name: ROUTE_NAMES.LOGIN});
}

/** 退出登录并返回登录视图。 */
async function handleLogout(): Promise<void> {
  loggingOut.value = true;

  try {
    await signOut();
  } finally {
    loggingOut.value = false;
    await router.replace({name: ROUTE_NAMES.LOGIN});
  }
}

onMounted(() => {
  if (isDatabaseEditable.value) {
    void loadSupportedDatabases();
  } else {
    loadingCatalog.value = false;
  }
});
</script>

<template>
  <AuthLayout :size="confirmResult ? 'sm' : 'md'">
    <FlCard v-if="confirmResult">
      <template #header>
        <div class="bootstrap-complete__header">
          <span class="bootstrap-complete__icon" aria-hidden="true">
            <CheckCircle2 :size="20" />
          </span>
          <h1 class="bootstrap-view__title">
            {{ t('bootstrap.complete.title') }}
          </h1>
          <p class="bootstrap-view__subtitle">
            {{ t('bootstrap.complete.subtitle') }}
          </p>
        </div>
      </template>

      <div
        v-if="confirmResult.restartRequired"
        class="bootstrap-complete__body"
      >
        <FlAlert variant="info">
          {{ t('bootstrap.complete.restartRequired') }}
        </FlAlert>
      </div>

      <template #footer>
        <FlButton variant="primary" size="lg" block @click="handleGoToLogin">
          <span>{{ t('bootstrap.complete.goToLogin') }}</span>
          <ArrowRight :size="16" aria-hidden="true" />
        </FlButton>
      </template>
    </FlCard>

    <div v-else class="bootstrap-view">
      <header class="bootstrap-view__header">
        <h1 class="bootstrap-view__title">
          {{
            isUpgrading
              ? t('bootstrap.flow.upgradeTitle')
              : t('bootstrap.flow.title')
          }}
        </h1>
        <p class="bootstrap-view__subtitle">
          {{
            isUpgrading
              ? t('bootstrap.flow.upgradeSubtitle')
              : t('bootstrap.flow.subtitle')
          }}
        </p>
      </header>

      <div class="bootstrap-view__steps">
        <BootstrapStepCard
          :step-number="1"
          :title="t('bootstrap.database.title')"
          :subtitle="t('bootstrap.database.subtitle')"
          :summary="databaseSummaryText"
          :completed="isDatabaseCompleted"
          :expanded="activeStepId === BOOTSTRAP_STEP_ID.DATABASE"
          :disabled="!isDatabaseEditable"
          :status-text="
            isUpgrading && isDatabaseCompleted && !isDatabaseEditable
              ? t('bootstrap.flow.completedStatus')
              : undefined
          "
          @toggle="toggleStep(BOOTSTRAP_STEP_ID.DATABASE, !isDatabaseEditable)"
        >
          <Transition name="fl-fade" mode="out-in">
            <div
              v-if="loadingCatalog"
              key="loading"
              class="bootstrap-view__loading"
              role="status"
            >
              <LoaderCircle
                class="bootstrap-view__spinner"
                :size="18"
                aria-hidden="true"
              />
              <span>{{ t('bootstrap.database.loadingCatalog') }}</span>
            </div>

            <div
              v-else-if="loadError"
              key="error"
              class="bootstrap-view__error-state"
            >
              <FlAlert variant="error">
                {{ loadError }}
              </FlAlert>
              <FlButton variant="secondary" @click="loadSupportedDatabases">
                <RefreshCw :size="15" aria-hidden="true" />
                <span>{{ t('bootstrap.database.retryLoad') }}</span>
              </FlButton>
            </div>

            <div v-else key="form" class="bootstrap-view__step-content">
              <Transition name="fl-fade-slide">
                <DatabaseTestResult
                  v-if="databaseTestResult"
                  :result="databaseTestResult"
                />
              </Transition>

              <DatabaseConfigForm
                :databases="databases"
                :initial-summary="databaseSummary"
                :loading="savingDatabase"
                :testing="testingDatabase"
                :error-message="databaseError"
                @test="handleDatabaseTest"
                @submit="handleDatabaseSubmit"
                @clear-error="clearDatabaseFeedback"
              />
            </div>
          </Transition>
        </BootstrapStepCard>

        <BootstrapStepCard
          :step-number="2"
          :title="t('bootstrap.instance.title')"
          :subtitle="t('bootstrap.instance.subtitle')"
          :summary="instanceSummaryText"
          :completed="isInstanceCompleted"
          :expanded="activeStepId === BOOTSTRAP_STEP_ID.INSTANCE"
          :disabled="!isInstanceEditable"
          :status-text="
            isUpgrading && isInstanceCompleted && !isInstanceEditable
              ? t('bootstrap.flow.completedStatus')
              : undefined
          "
          @toggle="toggleStep(BOOTSTRAP_STEP_ID.INSTANCE, !isInstanceEditable)"
        >
          <div class="bootstrap-view__step-content">
            <Transition name="fl-fade-slide">
              <InstanceTestResult
                v-if="instanceTestResult"
                :result="instanceTestResult"
              />
            </Transition>

            <InstanceConfigForm
              :initial-summary="instanceSummary"
              :loading="savingInstance"
              :testing="testingInstance"
              :error-message="instanceError"
              @test="handleInstanceTest"
              @submit="handleInstanceSubmit"
              @clear-error="clearInstanceFeedback"
            />
          </div>
        </BootstrapStepCard>

        <BootstrapStepCard
          v-if="!isUpgrading"
          :step-number="3"
          :title="t('bootstrap.confirm.title')"
          :subtitle="t('bootstrap.confirm.subtitle')"
          :expanded="activeStepId === BOOTSTRAP_STEP_ID.CONFIRM"
          :disabled="!canConfirm"
          :status-text="
            !canConfirm ? t('bootstrap.confirm.lockedHint') : undefined
          "
          @toggle="toggleStep(BOOTSTRAP_STEP_ID.CONFIRM, !canConfirm)"
        >
          <AdminConfirmForm
            :loading="confirming"
            :error-message="confirmError"
            @submit="handleConfirmSubmit"
            @clear-error="clearConfirmError"
          />
        </BootstrapStepCard>
      </div>

      <footer class="bootstrap-view__footer">
        <div v-if="bootstrapStatus" class="bootstrap-view__instance">
          <span class="bootstrap-view__instance-label">
            {{ t('bootstrap.instanceIdLabel') }}
          </span>
          <code class="bootstrap-view__instance-id">
            {{ bootstrapStatus.instanceId }}
          </code>
        </div>

        <FlButton
          variant="ghost"
          size="sm"
          :loading="loggingOut"
          :disabled="isBusy"
          @click="handleLogout"
        >
          <LogOut v-if="!loggingOut" :size="14" aria-hidden="true" />
          <span>
            {{ loggingOut ? t('session.loggingOut') : t('session.logout') }}
          </span>
        </FlButton>
      </footer>
    </div>
  </AuthLayout>
</template>

<style scoped>
.bootstrap-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.bootstrap-view__header {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.bootstrap-view__title {
  font-size: 1.375rem;
  font-weight: 600;
  letter-spacing: -0.025em;
  color: var(--fl-fg-primary);
}

.bootstrap-view__subtitle {
  font-size: 0.84375rem;
  line-height: 1.5;
  color: var(--fl-fg-secondary);
}

.bootstrap-view__steps {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
}

.bootstrap-view__loading {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--fl-space-2);
  padding: var(--fl-space-6) 0;
  font-size: 0.84375rem;
  color: var(--fl-fg-secondary);
}

.bootstrap-view__spinner {
  animation: bootstrap-spin 0.8s linear infinite;
}

.bootstrap-view__error-state {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--fl-space-4);
}

.bootstrap-view__step-content {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-5);
}

.bootstrap-view__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  padding-top: var(--fl-space-2);
  flex-wrap: wrap;
}

.bootstrap-view__instance {
  display: flex;
  align-items: center;
  gap: var(--fl-space-2);
  min-width: 0;
}

.bootstrap-view__instance-label {
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
  white-space: nowrap;
}

.bootstrap-view__instance-id {
  padding: 2px 6px;
  border-radius: 4px;
  background-color: var(--fl-bg-muted);
  color: var(--fl-fg-secondary);
  font-size: 0.71875rem;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 240px;
}

.bootstrap-complete__header {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-2);
}

.bootstrap-complete__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 2.25rem;
  margin-bottom: var(--fl-space-1);
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-bg-inverse);
  color: var(--fl-fg-inverse);
}

.bootstrap-complete__body {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

@keyframes bootstrap-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
