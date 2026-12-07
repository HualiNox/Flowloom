<script setup lang="ts">
/**
 * 环境变量管理组件（GitHub Actions / Buildkite 风格）：
 * - 页面头部 Toolbar：标题、计数、筛选与「添加变量」主按钮；
 * - 单层列表容器：空状态居中引导或高密度表格（名称/备注、值、更新时间、编辑/删除）；
 * - WORKFLOW 模式下以平级只读区块展示全局环境变量，并标注已被工作流覆盖的条目；
 * - 新增与编辑通过统一模态弹窗完成，避免页面顶部常驻表单与表格套娃边框。
 */

import {
  ArrowUpRight,
  Check,
  Copy,
  Globe,
  Pencil,
  Plus,
  RefreshCw,
  Search,
  Trash2,
  X,
} from '@lucide/vue';
import {computed, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {RouterLink, useRouter} from 'vue-router';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {BOOTSTRAP_ERROR_CODE} from '@/api/bootstrap/errorCodes';
import {ApiRequestError} from '@/api/common/httpClient';
import type {
  VariableScopeType,
  WorkflowVariableDto,
} from '@/api/workflow/types';
import {
  deleteWorkflowVariable,
  listWorkflowVariables,
  updateWorkflowVariable,
  upsertWorkflowVariable,
} from '@/api/workflow/variableApi';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';
import {useAuthSession} from '@/composables/useAuthSession';
import {ROUTE_NAMES} from '@/router/routes';
import {formatRunDateTime} from '@/utils/workflowTemplates';

interface Props {
  scopeType: VariableScopeType;
  scopeId?: string | null;
  variant?: 'page' | 'card';
}

const props = withDefaults(defineProps<Props>(), {
  scopeId: null,
  variant: 'page',
});

const emit = defineEmits<{
  changed: [];
}>();

const NAME_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*$/;
const RESERVED_NAMES = new Set(['get', 'has', 'all']);

const {t} = useI18n();
const router = useRouter();
const {refreshStatus, clearLocalSession} = useAuthSession();

const loading = ref<boolean>(false);
const savingModal = ref<boolean>(false);
const deletingId = ref<string | null>(null);
const confirmDeleteId = ref<string | null>(null);

const variables = ref<WorkflowVariableDto[]>([]);
const globalVariables = ref<WorkflowVariableDto[]>([]);
const errorBanner = ref<string | null>(null);
const searchQuery = ref<string>('');

const modalOpen = ref<boolean>(false);
const editingTarget = ref<WorkflowVariableDto | null>(null);
const modalName = ref<string>('');
const modalValue = ref<string>('');
const modalDescription = ref<string>('');
const modalError = ref<string | null>(null);

const copiedKey = ref<string | null>(null);
let copyResetTimer: ReturnType<typeof setTimeout> | null = null;
let loadController: AbortController | null = null;

const isWorkflowScope = computed(() => props.scopeType === 'WORKFLOW');
const normalizedScopeId = computed(() => props.scopeId?.trim() ?? '');
const scopeReady = computed(
  () => !isWorkflowScope.value || normalizedScopeId.value.length > 0,
);

const workflowNameSet = computed(
  () => new Set(variables.value.map((item) => item.name)),
);

const filteredVariables = computed<WorkflowVariableDto[]>(() => {
  const q = searchQuery.value.trim().toLowerCase();
  if (!q) {
    return variables.value;
  }
  return variables.value.filter(
    (item) =>
      item.name.toLowerCase().includes(q) ||
      (item.description ?? '').toLowerCase().includes(q),
  );
});

const showInheritedSection = computed(
  () => isWorkflowScope.value && globalVariables.value.length > 0,
);

function validateVariableName(raw: string): string | null {
  const trimmed = raw.trim();
  if (!trimmed) {
    return t('workflows.variables.nameRequired');
  }
  if (!NAME_PATTERN.test(trimmed) || RESERVED_NAMES.has(trimmed)) {
    return t('workflows.variables.nameInvalid');
  }
  return null;
}

async function handleApiAuthError(error: unknown): Promise<boolean> {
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
    error.code === BOOTSTRAP_ERROR_CODE.INSTANCE_NOT_INITIALIZED
  ) {
    try {
      await refreshStatus();
      await router.replace({name: ROUTE_NAMES.BOOTSTRAP});
    } catch {
      clearLocalSession();
      await router.replace({name: ROUTE_NAMES.LOGIN});
    }
    return true;
  }
  return false;
}

function resolveErrorMessage(error: unknown, fallback: string): string {
  if (error instanceof ApiRequestError && error.message) {
    return error.message;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return fallback;
}

async function loadVariables(): Promise<void> {
  if (!scopeReady.value) {
    variables.value = [];
    globalVariables.value = [];
    errorBanner.value = null;
    return;
  }

  if (loadController) {
    loadController.abort();
  }
  const controller = new AbortController();
  loadController = controller;
  loading.value = true;
  errorBanner.value = null;

  try {
    if (isWorkflowScope.value) {
      const [scopedRes, globalRes] = await Promise.all([
        listWorkflowVariables(
          'WORKFLOW',
          normalizedScopeId.value,
          controller.signal,
        ),
        listWorkflowVariables('GLOBAL', null, controller.signal),
      ]);
      if (controller.signal.aborted) {
        return;
      }
      variables.value = scopedRes.items;
      globalVariables.value = globalRes.items;
    } else {
      const res = await listWorkflowVariables('GLOBAL', null, controller.signal);
      if (controller.signal.aborted) {
        return;
      }
      variables.value = res.items;
      globalVariables.value = [];
    }
  } catch (error) {
    if (controller.signal.aborted) {
      return;
    }
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorMessage(
      error,
      t('workflows.variables.loadError'),
    );
  } finally {
    if (loadController === controller) {
      loadController = null;
    }
    loading.value = false;
  }
}

function openCreateModal(): void {
  editingTarget.value = null;
  modalName.value = '';
  modalValue.value = '';
  modalDescription.value = '';
  modalError.value = null;
  confirmDeleteId.value = null;
  modalOpen.value = true;
}

function openEditModal(item: WorkflowVariableDto): void {
  editingTarget.value = item;
  modalName.value = item.name;
  modalValue.value = item.value;
  modalDescription.value = item.description ?? '';
  modalError.value = null;
  confirmDeleteId.value = null;
  modalOpen.value = true;
}

function closeModal(): void {
  if (savingModal.value) {
    return;
  }
  modalOpen.value = false;
  editingTarget.value = null;
  modalError.value = null;
}

async function handleModalSubmit(): Promise<void> {
  if (!scopeReady.value || savingModal.value) {
    return;
  }
  modalError.value = null;

  const trimmedName = modalName.value.trim();
  const validationErr = validateVariableName(trimmedName);
  if (validationErr) {
    modalError.value = validationErr;
    return;
  }

  savingModal.value = true;
  try {
    if (editingTarget.value) {
      await updateWorkflowVariable(editingTarget.value.id, {
        name: trimmedName,
        value: modalValue.value,
        description: modalDescription.value.trim() || null,
      });
    } else {
      await upsertWorkflowVariable({
        scopeType: props.scopeType,
        scopeId: isWorkflowScope.value ? normalizedScopeId.value : undefined,
        name: trimmedName,
        value: modalValue.value,
        description: modalDescription.value.trim() || null,
      });
    }
    modalOpen.value = false;
    editingTarget.value = null;
    await loadVariables();
    emit('changed');
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    modalError.value = resolveErrorMessage(
      error,
      t('workflows.variables.saveError'),
    );
  } finally {
    savingModal.value = false;
  }
}

async function handleDelete(item: WorkflowVariableDto): Promise<void> {
  if (deletingId.value) {
    return;
  }
  deletingId.value = item.id;
  errorBanner.value = null;
  try {
    await deleteWorkflowVariable(item.id);
    confirmDeleteId.value = null;
    await loadVariables();
    emit('changed');
  } catch (error) {
    if (await handleApiAuthError(error)) {
      return;
    }
    errorBanner.value = resolveErrorMessage(
      error,
      t('workflows.variables.deleteError'),
    );
  } finally {
    deletingId.value = null;
  }
}

async function copyText(key: string, text: string): Promise<void> {
  try {
    await navigator.clipboard.writeText(text);
    copiedKey.value = key;
    if (copyResetTimer !== null) {
      clearTimeout(copyResetTimer);
    }
    copyResetTimer = setTimeout(() => {
      copiedKey.value = null;
      copyResetTimer = null;
    }, 1500);
  } catch {
    // 忽略剪贴板权限受限
  }
}

function handleBackdropClick(event: MouseEvent): void {
  if (event.target === event.currentTarget && !savingModal.value) {
    closeModal();
  }
}

watch(
  () => [props.scopeType, props.scopeId],
  () => {
    confirmDeleteId.value = null;
    searchQuery.value = '';
    modalOpen.value = false;
    editingTarget.value = null;
    void loadVariables();
  },
  {immediate: true},
);

onUnmounted(() => {
  if (loadController) {
    loadController.abort();
    loadController = null;
  }
  if (copyResetTimer !== null) {
    clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
});
</script>

<template>
  <div class="var-root" :class="{'var-root--card': variant === 'card'}">
    <!-- 主区域：当前作用域变量 -->
    <section class="var-section">
      <div class="var-toolbar">
        <div class="var-toolbar__heading">
          <div class="var-toolbar__title-row">
            <h2
              class="var-toolbar__title"
              :class="{'var-toolbar__title--card': variant === 'card'}"
            >
              {{
                isWorkflowScope
                  ? t('workflows.variables.workflowTitle')
                  : t('workflows.variables.globalTitle')
              }}
            </h2>
            <span v-if="scopeReady" class="var-count-pill">
              {{ variables.length }}
            </span>
          </div>
          <p class="var-toolbar__subtitle">
            {{
              isWorkflowScope
                ? t('workflows.variables.workflowSubtitle')
                : t('workflows.variables.globalSubtitle')
            }}
          </p>
        </div>

        <div v-if="scopeReady" class="var-toolbar__actions">
          <div v-if="variables.length > 0" class="var-search">
            <Search :size="13" class="var-search__icon" aria-hidden="true" />
            <input
              v-model="searchQuery"
              type="text"
              class="var-search__input"
              :placeholder="t('workflows.variables.searchPlaceholder')"
            />
          </div>

          <FlButton
            variant="secondary"
            size="sm"
            :loading="loading"
            @click="loadVariables"
          >
            <RefreshCw v-if="!loading" :size="13" aria-hidden="true" />
            <span>{{ t('workflows.variables.refreshAction') }}</span>
          </FlButton>

          <FlButton variant="primary" size="sm" @click="openCreateModal">
            <Plus :size="13" aria-hidden="true" />
            <span>{{ t('workflows.variables.addButton') }}</span>
          </FlButton>
        </div>
      </div>

      <FlAlert v-if="!scopeReady" variant="info">
        {{ t('workflows.variables.saveWorkflowFirst') }}
      </FlAlert>

      <template v-else>
        <Transition name="fl-fade-slide">
          <FlAlert v-if="errorBanner" variant="error">
            <div class="var-alert-row">
              <span>{{ errorBanner }}</span>
              <button
                type="button"
                class="var-icon-btn"
                @click="errorBanner = null"
              >
                <X :size="13" aria-hidden="true" />
              </button>
            </div>
          </FlAlert>
        </Transition>

        <!-- 空态 -->
        <div v-if="variables.length === 0 && !loading" class="var-empty-box">
          <div class="var-empty-box__title">
            {{ t('workflows.variables.emptyTitle') }}
          </div>
          <p class="var-empty-box__desc">
            {{
              isWorkflowScope
                ? t('workflows.variables.emptyWorkflowDesc')
                : t('workflows.variables.emptyGlobalDesc')
            }}
          </p>
          <FlButton variant="primary" size="sm" @click="openCreateModal">
            <Plus :size="13" aria-hidden="true" />
            <span>{{ t('workflows.variables.addButton') }}</span>
          </FlButton>
        </div>

        <!-- 筛选无结果 -->
        <div
          v-else-if="filteredVariables.length === 0 && !loading"
          class="var-empty-box"
        >
          <p class="var-empty-box__desc">
            {{ t('workflows.variables.noSearchMatches') }}
          </p>
          <FlButton variant="secondary" size="sm" @click="searchQuery = ''">
            {{ t('workflows.variables.resetSearch') }}
          </FlButton>
        </div>

        <!-- 变量表格 -->
        <div
          v-else-if="filteredVariables.length > 0"
          class="var-list-box"
          :class="{'var-list-box--flat': variant === 'card'}"
        >
          <table class="var-table">
            <thead>
              <tr>
                <th>{{ t('workflows.variables.colName') }}</th>
                <th>{{ t('workflows.variables.colValue') }}</th>
                <th class="var-col-updated">
                  {{ t('workflows.variables.colUpdated') }}
                </th>
                <th class="var-col-actions">
                  {{ t('workflows.variables.colActions') }}
                </th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="item in filteredVariables" :key="item.id">
                <td>
                  <div class="var-name-block">
                    <div class="var-name-row">
                      <code class="var-name-text">{{ item.name }}</code>
                      <button
                        type="button"
                        class="var-copy-inline"
                        :title="
                          t('workflows.variables.copyUsage', {name: item.name})
                        "
                        @click="
                          copyText(`snippet:${item.id}`, `env.${item.name}`)
                        "
                      >
                        <Check
                          v-if="copiedKey === `snippet:${item.id}`"
                          :size="11"
                          aria-hidden="true"
                        />
                        <Copy v-else :size="11" aria-hidden="true" />
                        <span>env.{{ item.name }}</span>
                      </button>
                    </div>
                    <p v-if="item.description" class="var-desc-sub">
                      {{ item.description }}
                    </p>
                  </div>
                </td>

                <td>
                  <div class="var-value-row">
                    <code
                      v-if="item.value !== ''"
                      class="var-value-code"
                      :title="item.value"
                    >
                      {{ item.value }}
                    </code>
                    <span v-else class="var-empty-val">
                      {{ t('workflows.variables.emptyValueTag') }}
                    </span>
                    <button
                      v-if="item.value !== ''"
                      type="button"
                      class="var-mini-btn"
                      :title="t('workflows.variables.copyValue')"
                      @click="copyText(`val:${item.id}`, item.value)"
                    >
                      <Check
                        v-if="copiedKey === `val:${item.id}`"
                        :size="12"
                        aria-hidden="true"
                      />
                      <Copy v-else :size="12" aria-hidden="true" />
                    </button>
                  </div>
                </td>

                <td class="var-time-cell">
                  {{ formatRunDateTime(item.updatedAt) }}
                </td>

                <td class="var-actions-cell">
                  <template v-if="confirmDeleteId === item.id">
                    <FlButton
                      variant="danger"
                      size="sm"
                      :loading="deletingId === item.id"
                      @click="handleDelete(item)"
                    >
                      {{ t('workflows.variables.confirmDeleteAction') }}
                    </FlButton>
                    <FlButton
                      variant="secondary"
                      size="sm"
                      :disabled="deletingId === item.id"
                      @click="confirmDeleteId = null"
                    >
                      {{ t('workflows.variables.cancelAction') }}
                    </FlButton>
                  </template>
                  <template v-else>
                    <button
                      type="button"
                      class="var-row-action"
                      :title="t('workflows.variables.editAction')"
                      @click="openEditModal(item)"
                    >
                      <Pencil :size="13" aria-hidden="true" />
                    </button>
                    <button
                      type="button"
                      class="var-row-action var-row-action--danger"
                      :title="t('workflows.variables.deleteAction')"
                      @click="confirmDeleteId = item.id"
                    >
                      <Trash2 :size="13" aria-hidden="true" />
                    </button>
                  </template>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
    </section>

    <!-- 平级次区域（仅在 WORKFLOW 模式且全局配置存在时显示） -->
    <section v-if="showInheritedSection" class="var-section">
      <div class="var-toolbar">
        <div class="var-toolbar__heading">
          <div class="var-toolbar__title-row">
            <Globe :size="14" class="var-global-icon" aria-hidden="true" />
            <h2 class="var-toolbar__title">
              {{ t('workflows.variables.inheritedTitle') }}
            </h2>
            <span class="var-count-pill">{{ globalVariables.length }}</span>
          </div>
          <p class="var-toolbar__subtitle">
            {{ t('workflows.variables.inheritedSubtitle') }}
          </p>
        </div>

        <RouterLink
          :to="{name: ROUTE_NAMES.VARIABLES}"
          class="var-settings-link"
        >
          <span>{{ t('workflows.variables.manageGlobalLink') }}</span>
          <ArrowUpRight :size="13" aria-hidden="true" />
        </RouterLink>
      </div>

      <div class="var-list-box">
        <table class="var-table">
          <thead>
            <tr>
              <th>{{ t('workflows.variables.colName') }}</th>
              <th>{{ t('workflows.variables.colValue') }}</th>
              <th class="var-col-updated">
                {{ t('workflows.variables.colUpdated') }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="item in globalVariables"
              :key="item.id"
              :class="{
                'var-row--overridden': workflowNameSet.has(item.name),
              }"
            >
              <td>
                <div class="var-name-block">
                  <div class="var-name-row">
                    <code class="var-name-text">{{ item.name }}</code>
                    <span
                      v-if="workflowNameSet.has(item.name)"
                      class="var-overridden-pill"
                    >
                      {{ t('workflows.variables.overriddenBadge') }}
                    </span>
                  </div>
                  <p v-if="item.description" class="var-desc-sub">
                    {{ item.description }}
                  </p>
                </div>
              </td>
              <td>
                <code
                  v-if="item.value !== ''"
                  class="var-value-code"
                  :class="{
                    'var-value-code--strike': workflowNameSet.has(item.name),
                  }"
                  :title="item.value"
                >
                  {{ item.value }}
                </code>
                <span v-else class="var-empty-val">
                  {{ t('workflows.variables.emptyValueTag') }}
                </span>
              </td>
              <td class="var-time-cell">
                {{ formatRunDateTime(item.updatedAt) }}
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <!-- 添加 / 编辑变量弹窗 -->
    <Teleport to="body">
      <Transition name="fl-fade-slide">
        <div
          v-if="modalOpen"
          class="var-modal-backdrop"
          role="dialog"
          aria-modal="true"
          :aria-label="
            editingTarget
              ? t('workflows.variables.modalEditTitle')
              : t('workflows.variables.modalCreateTitle')
          "
          @click="handleBackdropClick"
        >
          <div class="var-modal">
            <header class="var-modal__header">
              <h2 class="var-modal__title">
                {{
                  editingTarget
                    ? t('workflows.variables.modalEditTitle')
                    : t('workflows.variables.modalCreateTitle')
                }}
              </h2>
              <button
                type="button"
                class="var-modal__close"
                :disabled="savingModal"
                @click="closeModal"
              >
                <X :size="15" aria-hidden="true" />
              </button>
            </header>

            <form class="var-modal__body" @submit.prevent="handleModalSubmit">
              <FlAlert v-if="modalError" variant="error">
                {{ modalError }}
              </FlAlert>

              <div class="var-modal-field">
                <label class="var-modal-field__label">
                  {{ t('workflows.variables.nameLabel') }}
                </label>
                <FlInput
                  v-model="modalName"
                  :placeholder="t('workflows.variables.namePlaceholder')"
                  :disabled="savingModal"
                />
              </div>

              <div class="var-modal-field">
                <label class="var-modal-field__label">
                  {{ t('workflows.variables.valueLabel') }}
                </label>
                <textarea
                  v-model="modalValue"
                  rows="3"
                  spellcheck="false"
                  class="var-modal-textarea"
                  :placeholder="t('workflows.variables.valuePlaceholder')"
                  :disabled="savingModal"
                />
              </div>

              <div class="var-modal-field">
                <label class="var-modal-field__label">
                  {{ t('workflows.variables.descriptionLabel') }}
                </label>
                <FlInput
                  v-model="modalDescription"
                  :placeholder="t('workflows.variables.descriptionPlaceholder')"
                  :disabled="savingModal"
                />
              </div>

              <footer class="var-modal__footer">
                <FlButton
                  type="button"
                  variant="secondary"
                  size="sm"
                  :disabled="savingModal"
                  @click="closeModal"
                >
                  {{ t('workflows.variables.cancelAction') }}
                </FlButton>
                <FlButton
                  type="submit"
                  variant="primary"
                  size="sm"
                  :loading="savingModal"
                >
                  <span>{{
                    savingModal
                      ? t('workflows.variables.saving')
                      : editingTarget
                        ? t('workflows.variables.saveSubmit')
                        : t('workflows.variables.createSubmit')
                  }}</span>
                </FlButton>
              </footer>
            </form>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped>
.var-root {
  display: flex;
  flex-direction: column;
  gap: 28px;
}

.var-root--card {
  gap: 16px;
}

.var-section {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.var-toolbar {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.var-toolbar__heading {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.var-toolbar__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.var-global-icon {
  color: var(--fl-fg-muted);
}

.var-toolbar__title {
  margin: 0;
  font-size: 0.9375rem;
  font-weight: 600;
  letter-spacing: -0.01em;
  color: var(--fl-fg-primary);
}

.var-toolbar__title--card {
  font-size: 0.90625rem;
}

.var-count-pill {
  padding: 1px 7px;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  font-weight: 500;
}

.var-toolbar__subtitle {
  margin: 0;
  font-size: 0.78125rem;
  color: var(--fl-fg-secondary);
}

.var-toolbar__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.var-search {
  position: relative;
  display: inline-flex;
  align-items: center;
}

.var-search__icon {
  position: absolute;
  left: 9px;
  color: var(--fl-fg-muted);
  pointer-events: none;
}

.var-search__input {
  width: 200px;
  height: 1.875rem;
  padding: 0 10px 0 28px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-size: 0.78125rem;
  outline: none;
  transition:
    border-color var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast);
}

.var-search__input::placeholder {
  color: var(--fl-fg-muted);
}

.var-search__input:focus {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.var-settings-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 10px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  font-size: 0.75rem;
  font-weight: 500;
  text-decoration: none;
  transition:
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.var-settings-link:hover {
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-strong);
  background: var(--fl-bg-subtle);
}

.var-alert-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
}

.var-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.var-empty-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 40px 20px;
  border: 1px dashed var(--fl-border-default);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  text-align: center;
}

.var-empty-box__title {
  font-size: 0.875rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.var-empty-box__desc {
  margin: 0 0 6px;
  font-size: 0.78125rem;
  color: var(--fl-fg-muted);
  max-width: 440px;
}

.var-list-box {
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-lg);
  background: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-card);
  overflow-x: auto;
}

.var-list-box--flat {
  border-radius: var(--fl-radius-md);
  box-shadow: none;
}

.var-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 0.78125rem;
}

.var-table th {
  padding: 9px 16px;
  text-align: left;
  font-size: 0.71875rem;
  font-weight: 600;
  color: var(--fl-fg-muted);
  border-bottom: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  white-space: nowrap;
}

.var-table td {
  padding: 12px 16px;
  border-bottom: 1px solid var(--fl-border-subtle);
  vertical-align: middle;
}

.var-table tbody tr {
  transition: background var(--fl-transition-fast);
}

.var-table tbody tr:hover {
  background: var(--fl-bg-hover);
}

.var-table tbody tr:last-child td {
  border-bottom: none;
}

.var-row--overridden {
  opacity: 0.72;
}

.var-col-updated {
  width: 170px;
}

.var-col-actions {
  width: 120px;
  text-align: right;
}

.var-name-block {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.var-name-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.var-name-text {
  font-family: var(--fl-font-mono);
  font-size: 0.8125rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.var-copy-inline {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 6px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-muted);
  font-family: var(--fl-font-mono);
  font-size: 0.6875rem;
  cursor: pointer;
  opacity: 0.75;
  transition:
    opacity var(--fl-transition-fast),
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.var-table tbody tr:hover .var-copy-inline {
  opacity: 1;
}

.var-copy-inline:hover {
  color: var(--fl-accent);
  border-color: var(--fl-accent-border);
}

.var-desc-sub {
  margin: 0;
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
  line-height: 1.4;
}

.var-overridden-pill {
  padding: 1px 7px;
  border-radius: var(--fl-radius-full);
  background: var(--fl-status-warn-bg);
  border: 1px solid var(--fl-status-warn-border);
  color: var(--fl-status-warn);
  font-size: 0.6875rem;
  font-weight: 500;
}

.var-value-row {
  display: flex;
  align-items: center;
  gap: 6px;
  max-width: 380px;
}

.var-value-code {
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  color: var(--fl-fg-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.var-value-code--strike {
  text-decoration: line-through;
  color: var(--fl-fg-muted);
}

.var-empty-val {
  font-size: 0.71875rem;
  font-style: italic;
  color: var(--fl-fg-muted);
}

.var-mini-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 1.5rem;
  flex-shrink: 0;
  border-radius: var(--fl-radius-sm);
  border: 1px solid transparent;
  background: transparent;
  color: var(--fl-fg-muted);
  cursor: pointer;
}

.var-mini-btn:hover {
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-primary);
}

.var-time-cell {
  font-family: var(--fl-font-mono);
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
  white-space: nowrap;
}

.var-actions-cell {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
}

.var-row-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 1.75rem;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background: var(--fl-bg-surface);
  color: var(--fl-fg-secondary);
  cursor: pointer;
  transition:
    background var(--fl-transition-fast),
    color var(--fl-transition-fast),
    border-color var(--fl-transition-fast);
}

.var-row-action:hover {
  background: var(--fl-bg-subtle);
  border-color: var(--fl-border-default);
  color: var(--fl-fg-primary);
}

.var-row-action--danger:hover {
  background: var(--fl-status-error-bg);
  border-color: var(--fl-status-error-border);
  color: var(--fl-status-error);
}

/* Modal */
.var-modal-backdrop {
  position: fixed;
  inset: 0;
  z-index: 90;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(11, 14, 15, 0.56);
  backdrop-filter: blur(2px);
}

.var-modal {
  width: 100%;
  max-width: 480px;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-popover);
  overflow: hidden;
}

.var-modal__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 15px 20px;
  border-bottom: 1px solid var(--fl-border-subtle);
}

.var-modal__title {
  margin: 0;
  font-size: 0.9375rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.var-modal__close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 1.75rem;
  border: 1px solid transparent;
  border-radius: var(--fl-radius-sm);
  background: transparent;
  color: var(--fl-fg-muted);
  cursor: pointer;
}

.var-modal__close:hover:not(:disabled) {
  background: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.var-modal__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px 20px;
}

.var-modal-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.var-modal-field__label {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.var-modal-textarea {
  width: 100%;
  padding: 8px 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-editor);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 0.78125rem;
  line-height: 1.5;
  resize: vertical;
  outline: none;
}

.var-modal-textarea:focus {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.var-modal__footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--fl-border-subtle);
}

@media (max-width: 720px) {
  .var-search__input {
    width: 150px;
  }

  .var-col-updated,
  .var-time-cell {
    display: none;
  }
}
</style>
