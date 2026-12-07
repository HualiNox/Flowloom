<script setup lang="ts">
/**
 * Buildkite 风格「新建运行（New Build）」模态弹窗：
 * 支持填写本次构建备注（message）、按「指定设备（agentId）」或「标签队列（agentTags）」路由执行、
 * 临时环境变量覆盖（env）以及自定义 JSON 运行参数（bindings）；提交后以异步模式派发并由父视图直接切入实时 SSE 构建详情。
 */

import {
  ChevronDown,
  ChevronRight,
  Play,
  Plus,
  Server,
  Tag,
  Trash2,
  X,
} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import type {AgentItem} from '@/api/agent/types';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlInput from '@/components/base/FlInput.vue';
import FlSelect, {type FlSelectOption} from '@/components/base/FlSelect.vue';
import AgentTagSelector from '@/components/workflow/AgentTagSelector.vue';

export interface NewBuildPayload {
  message?: string;
  agentId?: string;
  agentTags?: string[];
  bindings?: Record<string, unknown>;
  env?: Record<string, string>;
}

type RoutingMode = 'device' | 'tags';

interface EnvOverrideRow {
  name: string;
  value: string;
}

const ENV_NAME_PATTERN = /^[A-Za-z_][A-Za-z0-9_]*$/;
const RESERVED_ENV_NAMES = new Set(['get', 'has', 'all']);

interface Props {
  open: boolean;
  workflowName: string;
  defaultAgentId?: string | null;
  defaultAgentTags?: readonly string[];
  agents: readonly AgentItem[];
  submitting?: boolean;
  errorMessage?: string | null;
}

const props = withDefaults(defineProps<Props>(), {
  defaultAgentId: null,
  defaultAgentTags: () => [],
  submitting: false,
  errorMessage: null,
});

const emit = defineEmits<{
  close: [];
  submit: [payload: NewBuildPayload];
}>();

const {t} = useI18n();

const message = ref<string>('');
const routingMode = ref<RoutingMode>('device');
const selectedAgentId = ref<string>('');
const selectedAgentTags = ref<string[]>([]);
const routingError = ref<string | null>(null);
const showEnvOverrides = ref<boolean>(false);
const envRows = ref<EnvOverrideRow[]>([]);
const envError = ref<string | null>(null);
const showParams = ref<boolean>(false);
const paramsJson = ref<string>('{}');
const jsonError = ref<string | null>(null);

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      message.value = '';
      const presetId = props.defaultAgentId?.trim() ?? '';
      const presetTags = (props.defaultAgentTags ?? [])
        .map((tag) => tag.trim())
        .filter(Boolean);
      if (presetId) {
        routingMode.value = 'device';
        selectedAgentId.value = presetId;
        selectedAgentTags.value = [];
      } else if (presetTags.length > 0) {
        routingMode.value = 'tags';
        selectedAgentId.value = '';
        selectedAgentTags.value = presetTags;
      } else {
        routingMode.value = 'device';
        selectedAgentId.value = '';
        selectedAgentTags.value = [];
      }
      routingError.value = null;
      showEnvOverrides.value = false;
      envRows.value = [];
      envError.value = null;
      showParams.value = false;
      paramsJson.value = '{}';
      jsonError.value = null;
    }
  },
);

const instanceDefaultAgent = computed(
  () => props.agents.find((a) => a.isDefault) ?? null,
);

const agentOptions = computed<FlSelectOption[]>(() => {
  const defaultLabel = instanceDefaultAgent.value
    ? t('workflows.form.agentDefaultWithTarget', {
        target:
          instanceDefaultAgent.value.hostname || instanceDefaultAgent.value.id,
      })
    : t('workflows.form.agentDefaultUnset');
  const opts: FlSelectOption[] = [{value: '', label: defaultLabel}];
  for (const agent of props.agents) {
    const labelName = agent.hostname
      ? `${agent.hostname} (${agent.id})`
      : agent.id;
    const statusTag = agent.online
      ? t('workflows.form.agentOnlineTag')
      : t('workflows.form.agentOfflineTag');
    const tags = agent.isDefault
      ? `${statusTag} / ${t('workflows.form.agentDefaultTag')}`
      : statusTag;
    opts.push({
      value: agent.id,
      label: `${labelName} · ${tags}`,
    });
  }
  const preset = selectedAgentId.value.trim();
  if (preset && !props.agents.some((a) => a.id === preset)) {
    opts.push({value: preset, label: preset});
  }
  return opts;
});

function switchRoutingMode(mode: RoutingMode): void {
  routingMode.value = mode;
  routingError.value = null;
}

function toggleEnvOverrides(): void {
  showEnvOverrides.value = !showEnvOverrides.value;
  if (showEnvOverrides.value && envRows.value.length === 0) {
    envRows.value.push({name: '', value: ''});
  }
}

function addEnvRow(): void {
  envRows.value.push({name: '', value: ''});
  envError.value = null;
}

function removeEnvRow(idx: number): void {
  envRows.value.splice(idx, 1);
  envError.value = null;
}

function handleSubmit(): void {
  jsonError.value = null;
  routingError.value = null;
  envError.value = null;

  if (routingMode.value === 'tags' && selectedAgentTags.value.length === 0) {
    routingError.value = t('workflows.buildkite.routing.tagsRequired');
    return;
  }

  let envOverrides: Record<string, string> | undefined;
  if (showEnvOverrides.value && envRows.value.length > 0) {
    const map: Record<string, string> = {};
    for (const row of envRows.value) {
      const trimmedName = row.name.trim();
      if (!trimmedName && row.value === '') {
        continue;
      }
      if (
        !trimmedName ||
        !ENV_NAME_PATTERN.test(trimmedName) ||
        RESERVED_ENV_NAMES.has(trimmedName)
      ) {
        envError.value = t('workflows.buildkite.newBuild.envNameError');
        return;
      }
      map[trimmedName] = row.value;
    }
    if (Object.keys(map).length > 0) {
      envOverrides = map;
    }
  }

  let bindings: Record<string, unknown> | undefined;
  const trimmedJson = paramsJson.value.trim();
  if (showParams.value && trimmedJson && trimmedJson !== '{}') {
    try {
      const parsed: unknown = JSON.parse(trimmedJson);
      if (
        parsed === null ||
        typeof parsed !== 'object' ||
        Array.isArray(parsed)
      ) {
        jsonError.value = t('workflows.buildkite.newBuild.paramsObjectError');
        return;
      }
      bindings = parsed as Record<string, unknown>;
    } catch {
      jsonError.value = t('workflows.buildkite.newBuild.paramsJsonError');
      return;
    }
  }

  if (routingMode.value === 'tags') {
    emit('submit', {
      message: message.value.trim() || undefined,
      agentTags: [...selectedAgentTags.value],
      bindings,
      env: envOverrides,
    });
    return;
  }

  emit('submit', {
    message: message.value.trim() || undefined,
    agentId: selectedAgentId.value.trim() || undefined,
    bindings,
    env: envOverrides,
  });
}

function handleBackdropClick(event: MouseEvent): void {
  if (event.target === event.currentTarget && !props.submitting) {
    emit('close');
  }
}
</script>

<template>
  <Teleport to="body">
    <Transition name="fl-fade-slide">
      <div
        v-if="open"
        class="bk-modal-backdrop"
        role="dialog"
        aria-modal="true"
        :aria-label="t('workflows.buildkite.newBuild.title')"
        @click="handleBackdropClick"
      >
        <div class="bk-modal">
          <header class="bk-modal__header">
            <div>
              <h2 class="bk-modal__title">
                {{ t('workflows.buildkite.newBuild.title') }}
              </h2>
              <p class="bk-modal__subtitle">{{ workflowName }}</p>
            </div>
            <button
              type="button"
              class="bk-modal__close"
              :disabled="submitting"
              :aria-label="t('workflows.closeAlert')"
              @click="emit('close')"
            >
              <X :size="15" aria-hidden="true" />
            </button>
          </header>

          <form class="bk-modal__body" @submit.prevent="handleSubmit">
            <FlAlert v-if="errorMessage" variant="error">
              {{ errorMessage }}
            </FlAlert>

            <div class="bk-field">
              <label class="bk-field__label">
                {{ t('workflows.buildkite.newBuild.messageLabel') }}
              </label>
              <FlInput
                v-model="message"
                :placeholder="
                  t('workflows.buildkite.newBuild.messagePlaceholder')
                "
                :disabled="submitting"
              />
            </div>

            <div class="bk-field">
              <div class="bk-field__header-row">
                <label class="bk-field__label bk-field__label--icon">
                  <Tag
                    v-if="routingMode === 'tags'"
                    :size="13"
                    aria-hidden="true"
                  />
                  <Server v-else :size="13" aria-hidden="true" />
                  <span>{{ t('workflows.buildkite.newBuild.agentLabel') }}</span>
                </label>

                <div class="bk-seg" role="tablist">
                  <button
                    type="button"
                    role="tab"
                    :aria-selected="routingMode === 'device'"
                    class="bk-seg__btn"
                    :class="{'bk-seg__btn--active': routingMode === 'device'}"
                    :disabled="submitting"
                    @click="switchRoutingMode('device')"
                  >
                    <Server :size="11" aria-hidden="true" />
                    <span>{{ t('workflows.buildkite.routing.modeDevice') }}</span>
                  </button>
                  <button
                    type="button"
                    role="tab"
                    :aria-selected="routingMode === 'tags'"
                    class="bk-seg__btn"
                    :class="{'bk-seg__btn--active': routingMode === 'tags'}"
                    :disabled="submitting"
                    @click="switchRoutingMode('tags')"
                  >
                    <Tag :size="11" aria-hidden="true" />
                    <span>{{ t('workflows.buildkite.routing.modeTags') }}</span>
                  </button>
                </div>
              </div>

              <FlSelect
                v-if="routingMode === 'device'"
                v-model="selectedAgentId"
                :options="agentOptions"
                :disabled="submitting"
              />

              <AgentTagSelector
                v-else
                v-model="selectedAgentTags"
                :agents="agents"
                :disabled="submitting"
              />

              <p v-if="routingError" class="bk-field__error">
                {{ routingError }}
              </p>
            </div>

            <!-- 临时环境变量覆盖 -->
            <div class="bk-field">
              <div class="bk-field__header-row">
                <button
                  type="button"
                  class="bk-params-toggle"
                  @click="toggleEnvOverrides"
                >
                  <ChevronDown
                    v-if="showEnvOverrides"
                    :size="14"
                    aria-hidden="true"
                  />
                  <ChevronRight v-else :size="14" aria-hidden="true" />
                  <span>{{ t('workflows.buildkite.newBuild.envToggle') }}</span>
                </button>

                <button
                  v-if="showEnvOverrides"
                  type="button"
                  class="bk-env-add-btn"
                  :disabled="submitting"
                  @click="addEnvRow"
                >
                  <Plus :size="12" aria-hidden="true" />
                  <span>{{ t('workflows.buildkite.newBuild.envAddRow') }}</span>
                </button>
              </div>

              <div v-if="showEnvOverrides" class="bk-params-box">
                <div
                  v-for="(row, idx) in envRows"
                  :key="idx"
                  class="bk-env-row"
                >
                  <input
                    v-model="row.name"
                    type="text"
                    class="bk-env-input"
                    :placeholder="
                      t('workflows.buildkite.newBuild.envNamePlaceholder')
                    "
                    :disabled="submitting"
                  />
                  <input
                    v-model="row.value"
                    type="text"
                    class="bk-env-input"
                    :placeholder="
                      t('workflows.buildkite.newBuild.envValuePlaceholder')
                    "
                    :disabled="submitting"
                  />
                  <button
                    type="button"
                    class="bk-env-del-btn"
                    :title="t('workflows.buildkite.newBuild.envRemoveRow')"
                    :disabled="submitting"
                    @click="removeEnvRow(idx)"
                  >
                    <Trash2 :size="13" aria-hidden="true" />
                  </button>
                </div>

                <p v-if="envError" class="bk-field__error">{{ envError }}</p>
                <p v-else class="bk-field__hint">
                  {{ t('workflows.buildkite.newBuild.envHint') }}
                </p>
              </div>
            </div>

            <div class="bk-field">
              <button
                type="button"
                class="bk-params-toggle"
                @click="showParams = !showParams"
              >
                <ChevronDown v-if="showParams" :size="14" aria-hidden="true" />
                <ChevronRight v-else :size="14" aria-hidden="true" />
                <span>{{ t('workflows.buildkite.newBuild.paramsToggle') }}</span>
              </button>

              <div v-if="showParams" class="bk-params-box">
                <textarea
                  v-model="paramsJson"
                  class="bk-params-textarea"
                  rows="4"
                  spellcheck="false"
                  :disabled="submitting"
                  placeholder='{ "env": "staging" }'
                />
                <p v-if="jsonError" class="bk-field__error">{{ jsonError }}</p>
                <p v-else class="bk-field__hint">
                  {{ t('workflows.buildkite.newBuild.paramsHint') }}
                </p>
              </div>
            </div>

            <footer class="bk-modal__footer">
              <FlButton
                type="button"
                variant="secondary"
                size="sm"
                :disabled="submitting"
                @click="emit('close')"
              >
                {{ t('workflows.actions.cancelDelete') }}
              </FlButton>
              <FlButton
                type="submit"
                variant="primary"
                size="sm"
                :loading="submitting"
              >
                <Play v-if="!submitting" :size="13" aria-hidden="true" />
                <span>{{ t('workflows.buildkite.newBuild.submit') }}</span>
              </FlButton>
            </footer>
          </form>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.bk-modal-backdrop {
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

.bk-modal {
  width: 100%;
  max-width: 520px;
  max-height: 90vh;
  display: flex;
  flex-direction: column;
  border-radius: var(--fl-radius-lg);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-popover);
  overflow: hidden;
}

.bk-modal__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px 14px;
  border-bottom: 1px solid var(--fl-border-subtle);
}

.bk-modal__title {
  margin: 0;
  font-size: 0.9375rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.bk-modal__subtitle {
  margin: 2px 0 0;
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}

.bk-modal__close {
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

.bk-modal__close:hover:not(:disabled) {
  background: var(--fl-bg-hover);
  color: var(--fl-fg-primary);
}

.bk-modal__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px 20px;
  overflow-y: auto;
}

.bk-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.bk-field__header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.bk-field__label {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.bk-field__label--icon {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.bk-seg {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-subtle);
}

.bk-seg__btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border: none;
  border-radius: calc(var(--fl-radius-sm) - 2px);
  background: transparent;
  color: var(--fl-fg-muted);
  font-size: 0.6875rem;
  font-weight: 500;
  cursor: pointer;
  transition:
    background 0.12s ease,
    color 0.12s ease;
}

.bk-seg__btn:hover:not(:disabled) {
  color: var(--fl-fg-primary);
}

.bk-seg__btn--active {
  background: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
}

.bk-params-toggle {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  align-self: flex-start;
  padding: 2px 0;
  border: none;
  background: transparent;
  color: var(--fl-fg-secondary);
  font-size: 0.75rem;
  font-weight: 500;
  cursor: pointer;
}

.bk-params-toggle:hover {
  color: var(--fl-fg-primary);
}

.bk-params-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.bk-env-add-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: var(--fl-radius-sm);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-subtle);
  color: var(--fl-fg-secondary);
  font-size: 0.6875rem;
  font-weight: 500;
  cursor: pointer;
}

.bk-env-add-btn:hover:not(:disabled) {
  color: var(--fl-fg-primary);
  border-color: var(--fl-border-strong);
}

.bk-env-row {
  display: grid;
  grid-template-columns: minmax(110px, 1fr) minmax(130px, 1.3fr) 28px;
  gap: 6px;
  align-items: center;
}

.bk-env-input {
  width: 100%;
  min-width: 0;
  height: 2rem;
  padding: 0 9px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-editor);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  outline: none;
}

.bk-env-input:focus {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.bk-env-del-btn {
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

.bk-env-del-btn:hover:not(:disabled) {
  background: var(--fl-bg-hover);
  color: var(--fl-fg-error);
}

.bk-params-textarea {
  width: 100%;
  padding: 8px 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background: var(--fl-bg-editor);
  color: var(--fl-fg-primary);
  font-family: var(--fl-font-mono);
  font-size: 0.75rem;
  line-height: 1.5;
  resize: vertical;
  outline: none;
}

.bk-params-textarea:focus {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.bk-field__hint {
  margin: 0;
  font-size: 0.6875rem;
  color: var(--fl-fg-muted);
}

.bk-field__error {
  margin: 0;
  font-size: 0.6875rem;
  color: var(--fl-fg-error);
}

.bk-modal__footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--fl-border-subtle);
}
</style>
