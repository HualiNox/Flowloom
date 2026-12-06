<script setup lang="ts">
/**
 * 工作流加密密钥管理弹窗：
 * 允许管理员查看密钥名称与更新时间、新增/覆盖密钥值（不回显明文）以及删除密钥。
 */

import {KeyRound, Lock, Plus, Trash2, X} from '@lucide/vue';
import {ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {ApiRequestError} from '@/api/common/httpClient';
import {
  deleteWorkflowSecret,
  listWorkflowSecrets,
  putWorkflowSecret,
} from '@/api/workflow/workflowApi';
import type {WorkflowSecretItem} from '@/api/workflow/types';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';

const props = defineProps<{
  open: boolean;
}>();

const emit = defineEmits<{
  close: [];
  authError: [error: unknown];
}>();

const {t} = useI18n();

const NAME_REGEX = /^[A-Za-z][A-Za-z0-9_.-]{0,63}$/;

const items = ref<WorkflowSecretItem[]>([]);
const loading = ref(false);
const saving = ref(false);
const deletingName = ref<string | null>(null);
const confirmDeleteName = ref<string | null>(null);
const errorMessage = ref<string | null>(null);

const secretName = ref('');
const secretValue = ref('');

function resolveError(error: unknown, fallback: string): string {
  if (error instanceof ApiRequestError && error.message) {
    return error.message;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return fallback;
}

async function fetchSecrets(): Promise<void> {
  loading.value = true;
  errorMessage.value = null;
  try {
    const res = await listWorkflowSecrets();
    items.value = res.items;
  } catch (error) {
    emit('authError', error);
    errorMessage.value = resolveError(error, t('workflows.secrets.loadError'));
  } finally {
    loading.value = false;
  }
}

async function handleSave(): Promise<void> {
  const name = secretName.value.trim();
  const value = secretValue.value;
  if (!NAME_REGEX.test(name)) {
    errorMessage.value = t('workflows.secrets.invalidName');
    return;
  }
  if (!value) {
    errorMessage.value = t('workflows.secrets.emptyValue');
    return;
  }

  saving.value = true;
  errorMessage.value = null;
  try {
    await putWorkflowSecret(name, value);
    secretName.value = '';
    secretValue.value = '';
    await fetchSecrets();
  } catch (error) {
    emit('authError', error);
    errorMessage.value = resolveError(error, t('workflows.secrets.saveError'));
  } finally {
    saving.value = false;
  }
}

async function handleDelete(name: string): Promise<void> {
  if (confirmDeleteName.value !== name) {
    confirmDeleteName.value = name;
    return;
  }
  deletingName.value = name;
  errorMessage.value = null;
  try {
    await deleteWorkflowSecret(name);
    confirmDeleteName.value = null;
    await fetchSecrets();
  } catch (error) {
    emit('authError', error);
    errorMessage.value = resolveError(error, t('workflows.secrets.deleteError'));
  } finally {
    deletingName.value = null;
  }
}

function formatDateTime(iso?: string | null): string {
  if (!iso) {
    return '—';
  }
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString();
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      confirmDeleteName.value = null;
      void fetchSecrets();
    }
  },
);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      class="wf-secrets-backdrop"
      role="dialog"
      aria-modal="true"
      @click.self="emit('close')"
    >
      <div class="wf-secrets-modal">
        <header class="wf-secrets-modal__header">
          <div class="wf-secrets-modal__title-row">
            <KeyRound :size="16" aria-hidden="true" />
            <h2>{{ t('workflows.secrets.title') }}</h2>
          </div>
          <button
            type="button"
            class="wf-secrets-modal__close"
            :aria-label="t('workflows.secrets.close')"
            @click="emit('close')"
          >
            <X :size="16" />
          </button>
        </header>

        <div class="wf-secrets-modal__body">
          <p class="wf-secrets-hint">
            <Lock :size="13" aria-hidden="true" />
            <span>{{ t('workflows.secrets.hint') }}</span>
          </p>

          <FlAlert v-if="errorMessage" variant="error">
            {{ errorMessage }}
          </FlAlert>

          <form class="wf-secrets-form" @submit.prevent="handleSave">
            <FlInput
              v-model="secretName"
              :label="t('workflows.secrets.nameLabel')"
              :placeholder="t('workflows.secrets.namePlaceholder')"
              autocomplete="off"
            />
            <FlInput
              v-model="secretValue"
              type="password"
              :label="t('workflows.secrets.valueLabel')"
              :placeholder="t('workflows.secrets.valuePlaceholder')"
              autocomplete="new-password"
            />
            <div class="wf-secrets-form__actions">
              <FlButton
                type="submit"
                variant="primary"
                size="sm"
                :loading="saving"
              >
                <Plus v-if="!saving" :size="14" aria-hidden="true" />
                <span>{{ t('workflows.secrets.saveAction') }}</span>
              </FlButton>
            </div>
          </form>

          <div class="wf-secrets-list-wrap">
            <p v-if="loading" class="wf-secrets-empty">
              {{ t('workflows.secrets.loading') }}
            </p>
            <p v-else-if="items.length === 0" class="wf-secrets-empty">
              {{ t('workflows.secrets.empty') }}
            </p>
            <ul v-else class="wf-secrets-list">
              <li
                v-for="item in items"
                :key="item.name"
                class="wf-secrets-item"
              >
                <div class="wf-secrets-item__info">
                  <code class="wf-secrets-item__name">{{ item.name }}</code>
                  <span class="wf-secrets-item__time">
                    {{ t('workflows.secrets.updatedAt') }}:
                    {{ formatDateTime(item.updatedAt) }}
                  </span>
                </div>

                <div class="wf-secrets-item__actions">
                  <FlButton
                    v-if="confirmDeleteName === item.name"
                    variant="ghost"
                    size="sm"
                    @click="confirmDeleteName = null"
                  >
                    {{ t('workflows.secrets.cancelDelete') }}
                  </FlButton>
                  <FlButton
                    :variant="confirmDeleteName === item.name ? 'primary' : 'ghost'"
                    size="sm"
                    :loading="deletingName === item.name"
                    @click="handleDelete(item.name)"
                  >
                    <Trash2 v-if="deletingName !== item.name" :size="13" aria-hidden="true" />
                    <span>{{
                      confirmDeleteName === item.name
                        ? t('workflows.secrets.confirmDelete')
                        : t('workflows.secrets.deleteAction')
                    }}</span>
                  </FlButton>
                </div>
              </li>
            </ul>
          </div>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.wf-secrets-backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  background-color: rgba(9, 9, 11, 0.52);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
}

.wf-secrets-modal {
  width: 100%;
  max-width: 540px;
  max-height: 85vh;
  display: flex;
  flex-direction: column;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  overflow: hidden;
}

.wf-secrets-modal__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-bottom: 1px solid var(--fl-border-subtle);
}

.wf-secrets-modal__title-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.wf-secrets-modal__title-row h2 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.wf-secrets-modal__close {
  border: none;
  background: transparent;
  color: var(--fl-fg-muted);
  cursor: pointer;
  padding: 4px;
  border-radius: var(--fl-radius-sm);
  display: inline-flex;
  align-items: center;
}

.wf-secrets-modal__close:hover {
  background-color: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.wf-secrets-modal__body {
  padding: 16px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.wf-secrets-hint {
  margin: 0;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.wf-secrets-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--fl-border-subtle);
}

.wf-secrets-form__actions {
  display: flex;
  justify-content: flex-end;
}

.wf-secrets-list-wrap {
  display: flex;
  flex-direction: column;
}

.wf-secrets-empty {
  margin: 8px 0;
  font-size: 12px;
  color: var(--fl-fg-muted);
  text-align: center;
}

.wf-secrets-list {
  list-style: none;
  margin: 0;
  padding: 0;
  border: 1px solid var(--fl-border-subtle);
  border-radius: var(--fl-radius-sm);
  overflow: hidden;
}

.wf-secrets-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
}

.wf-secrets-item + .wf-secrets-item {
  border-top: 1px solid var(--fl-border-subtle);
}

.wf-secrets-item__info {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.wf-secrets-item__name {
  font-family: var(--fl-font-mono);
  font-size: 12.5px;
  font-weight: 600;
  color: var(--fl-fg-primary);
  overflow: hidden;
  text-overflow: ellipsis;
}

.wf-secrets-item__time {
  font-size: 11px;
  color: var(--fl-fg-muted);
}

.wf-secrets-item__actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
</style>
