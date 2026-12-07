<script setup lang="ts">
/**
 * 通用无障碍下拉选择框组件，视觉风格与 FlInput 保持一致，
 * 使用自定义 Teleport 弹出列表替代原生 select 菜单，确保浅色/深色主题与跨平台样式统一。
 */

import {Check, ChevronDown} from '@lucide/vue';
import {
  computed,
  nextTick,
  onBeforeUnmount,
  ref,
  useId,
  watch,
  type CSSProperties,
} from 'vue';

/** 下拉选项条目结构。 */
export interface FlSelectOption {
  readonly value: string;
  readonly label: string;
  readonly disabled?: boolean;
}

interface FlSelectProps {
  /** 当前选中项的值（配合 v-model 使用）。 */
  modelValue: string;
  /** 可选选项列表。 */
  options: readonly FlSelectOption[];
  /** 字段标签。 */
  label?: string;
  /** 未匹配到选中项时的占位文本。 */
  placeholder?: string;
  /** 校验错误信息；非空时切换为错误高亮态并绑定 aria-describedby。 */
  error?: string;
  /** 辅助说明文本（无错误时展示）。 */
  hint?: string;
  /** 是否禁用选择。 */
  disabled?: boolean;
  /** 是否必填。 */
  required?: boolean;
  /** 可选自定义 DOM id，未传入时自动生成唯一 id。 */
  id?: string;
  /** 原生表单字段名。 */
  name?: string;
}

const props = withDefaults(defineProps<FlSelectProps>(), {
  label: undefined,
  placeholder: '',
  error: undefined,
  hint: undefined,
  disabled: false,
  required: false,
  id: undefined,
  name: undefined,
});

const emit = defineEmits<{
  'update:modelValue': [value: string];
}>();

const generatedId = useId();
const selectId = computed(() => props.id ?? `fl-select-${generatedId}`);
const listboxId = computed(() => `${selectId.value}-listbox`);
const errorId = computed(() => `${selectId.value}-error`);
const hintId = computed(() => `${selectId.value}-hint`);

const triggerRef = ref<HTMLButtonElement | null>(null);
const menuRef = ref<HTMLDivElement | null>(null);
const isOpen = ref<boolean>(false);
const activeIndex = ref<number>(-1);
const placement = ref<'bottom' | 'top'>('bottom');
const menuStyle = ref<CSSProperties>({});

// 优先将错误信息关联到 aria-describedby，便于读屏器及时播报校验失败原因
const describedBy = computed(() => {
  if (props.error) {
    return errorId.value;
  }
  if (props.hint) {
    return hintId.value;
  }
  return undefined;
});

const selectedOption = computed<FlSelectOption | undefined>(() =>
  props.options.find((option) => option.value === props.modelValue),
);

const displayLabel = computed<string>(
  () => selectedOption.value?.label ?? props.placeholder,
);

const activeOptionId = computed<string | undefined>(() => {
  if (!isOpen.value || activeIndex.value < 0) {
    return undefined;
  }
  return `${selectId.value}-option-${activeIndex.value}`;
});

function optionDomId(index: number): string {
  return `${selectId.value}-option-${index}`;
}

function findInitialActiveIndex(): number {
  const selectedIndex = props.options.findIndex(
    (option) => option.value === props.modelValue && !option.disabled,
  );
  if (selectedIndex >= 0) {
    return selectedIndex;
  }
  return props.options.findIndex((option) => !option.disabled);
}

function findNextEnabledIndex(start: number, step: 1 | -1): number {
  const total = props.options.length;
  if (total === 0) {
    return -1;
  }
  for (let offset = 1; offset <= total; offset += 1) {
    const candidate = (start + step * offset + total) % total;
    if (!props.options[candidate]?.disabled) {
      return candidate;
    }
  }
  return -1;
}

function findEdgeEnabledIndex(fromEnd: boolean): number {
  if (!fromEnd) {
    return props.options.findIndex((option) => !option.disabled);
  }
  for (let i = props.options.length - 1; i >= 0; i -= 1) {
    if (!props.options[i]?.disabled) {
      return i;
    }
  }
  return -1;
}

function updateMenuPosition(): void {
  const trigger = triggerRef.value;
  if (!trigger) {
    return;
  }

  const rect = trigger.getBoundingClientRect();
  const viewportHeight = window.innerHeight;
  const gap = 4;
  const edgePadding = 8;
  const spaceBelow = Math.max(
    0,
    viewportHeight - rect.bottom - gap - edgePadding,
  );
  const spaceAbove = Math.max(0, rect.top - gap - edgePadding);
  const estimatedHeight = Math.min(260, props.options.length * 32 + 10);

  const openAbove =
    spaceBelow < Math.min(estimatedHeight, 160) && spaceAbove > spaceBelow;
  placement.value = openAbove ? 'top' : 'bottom';

  const maxHeight = Math.max(
    120,
    Math.min(260, openAbove ? spaceAbove : spaceBelow),
  );

  menuStyle.value = {
    position: 'fixed',
    left: `${rect.left}px`,
    width: `${rect.width}px`,
    maxHeight: `${maxHeight}px`,
    ...(openAbove
      ? {bottom: `${viewportHeight - rect.top + gap}px`}
      : {top: `${rect.bottom + gap}px`}),
  };
}

function scrollActiveOptionIntoView(): void {
  const menu = menuRef.value;
  if (!menu || activeIndex.value < 0) {
    return;
  }
  const activeElement = menu.querySelector<HTMLElement>(
    `#${CSS.escape(optionDomId(activeIndex.value))}`,
  );
  activeElement?.scrollIntoView({block: 'nearest'});
}

async function openMenu(): Promise<void> {
  if (props.disabled || props.options.length === 0 || isOpen.value) {
    return;
  }
  activeIndex.value = findInitialActiveIndex();
  updateMenuPosition();
  isOpen.value = true;
  await nextTick();
  updateMenuPosition();
  scrollActiveOptionIntoView();
}

function closeMenu(restoreFocus = false): void {
  if (!isOpen.value) {
    return;
  }
  isOpen.value = false;
  activeIndex.value = -1;
  if (restoreFocus) {
    triggerRef.value?.focus();
  }
}

function toggleMenu(): void {
  if (isOpen.value) {
    closeMenu();
  } else {
    void openMenu();
  }
}

function selectOption(option: FlSelectOption): void {
  if (option.disabled) {
    return;
  }
  if (option.value !== props.modelValue) {
    emit('update:modelValue', option.value);
  }
  closeMenu(true);
}

function handleTriggerKeydown(event: KeyboardEvent): void {
  if (props.disabled) {
    return;
  }

  switch (event.key) {
    case 'ArrowDown': {
      event.preventDefault();
      if (!isOpen.value) {
        void openMenu();
      } else {
        activeIndex.value = findNextEnabledIndex(activeIndex.value, 1);
        void nextTick(scrollActiveOptionIntoView);
      }
      break;
    }
    case 'ArrowUp': {
      event.preventDefault();
      if (!isOpen.value) {
        void openMenu();
      } else {
        const baseIndex =
          activeIndex.value < 0 ? props.options.length : activeIndex.value;
        activeIndex.value = findNextEnabledIndex(baseIndex, -1);
        void nextTick(scrollActiveOptionIntoView);
      }
      break;
    }
    case 'Home': {
      if (isOpen.value) {
        event.preventDefault();
        activeIndex.value = findEdgeEnabledIndex(false);
        void nextTick(scrollActiveOptionIntoView);
      }
      break;
    }
    case 'End': {
      if (isOpen.value) {
        event.preventDefault();
        activeIndex.value = findEdgeEnabledIndex(true);
        void nextTick(scrollActiveOptionIntoView);
      }
      break;
    }
    case 'Enter':
    case ' ': {
      event.preventDefault();
      if (!isOpen.value) {
        void openMenu();
      } else if (activeIndex.value >= 0) {
        const option = props.options[activeIndex.value];
        if (option) {
          selectOption(option);
        }
      }
      break;
    }
    case 'Escape': {
      if (isOpen.value) {
        event.preventDefault();
        closeMenu(true);
      }
      break;
    }
    case 'Tab': {
      if (isOpen.value) {
        closeMenu(false);
      }
      break;
    }
  }
}

function handleDocumentPointerDown(event: PointerEvent): void {
  const target = event.target as Node | null;
  if (!target) {
    return;
  }
  if (triggerRef.value?.contains(target) || menuRef.value?.contains(target)) {
    return;
  }
  closeMenu(false);
}

function handleViewportChange(): void {
  if (isOpen.value) {
    updateMenuPosition();
  }
}

watch(
  () => props.disabled,
  (disabled) => {
    if (disabled) {
      closeMenu(false);
    }
  },
);

watch(isOpen, (open) => {
  if (open) {
    document.addEventListener('pointerdown', handleDocumentPointerDown, true);
    window.addEventListener('resize', handleViewportChange, {passive: true});
    window.addEventListener('scroll', handleViewportChange, {
      passive: true,
      capture: true,
    });
  } else {
    document.removeEventListener(
      'pointerdown',
      handleDocumentPointerDown,
      true,
    );
    window.removeEventListener('resize', handleViewportChange);
    window.removeEventListener('scroll', handleViewportChange, true);
  }
});

onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', handleDocumentPointerDown, true);
  window.removeEventListener('resize', handleViewportChange);
  window.removeEventListener('scroll', handleViewportChange, true);
});
</script>

<template>
  <div class="fl-field">
    <label v-if="props.label" :for="selectId" class="fl-field__label">
      <span>{{ props.label }}</span>
    </label>

    <input
      v-if="props.name"
      type="hidden"
      :name="props.name"
      :value="props.modelValue"
    />

    <button
      :id="selectId"
      ref="triggerRef"
      type="button"
      role="combobox"
      aria-haspopup="listbox"
      :aria-expanded="isOpen"
      :aria-controls="listboxId"
      :aria-activedescendant="activeOptionId"
      :aria-invalid="Boolean(props.error)"
      :aria-describedby="describedBy"
      :aria-required="props.required || undefined"
      :disabled="props.disabled"
      :class="[
        'fl-select-trigger',
        {
          'fl-select-trigger--open': isOpen,
          'fl-select-trigger--error': Boolean(props.error),
          'fl-select-trigger--disabled': props.disabled,
        },
      ]"
      @click="toggleMenu"
      @keydown="handleTriggerKeydown"
    >
      <span v-if="$slots.prefix" class="fl-select-trigger__affix">
        <slot name="prefix" />
      </span>

      <span
        :class="[
          'fl-select-trigger__value',
          {'fl-select-trigger__value--placeholder': !selectedOption},
        ]"
      >
        {{ displayLabel }}
      </span>

      <span
        :class="[
          'fl-select-trigger__chevron',
          {'fl-select-trigger__chevron--open': isOpen},
        ]"
        aria-hidden="true"
      >
        <ChevronDown :size="14" />
      </span>
    </button>

    <Teleport to="body">
      <Transition name="fl-select-pop">
        <div
          v-if="isOpen"
          :id="listboxId"
          ref="menuRef"
          role="listbox"
          :aria-labelledby="props.label ? selectId : undefined"
          :style="menuStyle"
          :class="['fl-select-menu', `fl-select-menu--${placement}`]"
        >
          <button
            v-for="(option, index) in props.options"
            :id="optionDomId(index)"
            :key="option.value"
            type="button"
            role="option"
            tabindex="-1"
            :aria-selected="option.value === props.modelValue"
            :disabled="option.disabled"
            :class="[
              'fl-select-option',
              {
                'fl-select-option--selected': option.value === props.modelValue,
                'fl-select-option--active': index === activeIndex,
                'fl-select-option--disabled': option.disabled,
              },
            ]"
            @mouseenter="!option.disabled && (activeIndex = index)"
            @mousedown.prevent
            @click="selectOption(option)"
          >
            <span class="fl-select-option__label">{{ option.label }}</span>
            <Check
              v-if="option.value === props.modelValue"
              class="fl-select-option__check"
              :size="13"
              :stroke-width="2.25"
              aria-hidden="true"
            />
          </button>
        </div>
      </Transition>
    </Teleport>

    <p v-if="props.error" :id="errorId" class="fl-field__error" role="alert">
      {{ props.error }}
    </p>
    <p v-else-if="props.hint" :id="hintId" class="fl-field__hint">
      {{ props.hint }}
    </p>
  </div>
</template>

<style scoped>
.fl-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.fl-field__label {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-1);
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-primary);
}

.fl-select-trigger {
  width: 100%;
  display: flex;
  align-items: center;
  gap: var(--fl-space-2);
  height: 2.125rem;
  padding: 0 10px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  color: var(--fl-fg-primary);
  font-size: 0.8125rem;
  text-align: left;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    box-shadow var(--fl-transition-fast),
    background-color var(--fl-transition-fast);
}

.fl-select-trigger:hover:not(.fl-select-trigger--disabled) {
  border-color: var(--fl-fg-muted);
}

.fl-select-trigger:focus-visible:not(.fl-select-trigger--disabled),
.fl-select-trigger--open:not(.fl-select-trigger--disabled) {
  border-color: var(--fl-accent);
  box-shadow: var(--fl-focus-ring);
}

.fl-select-trigger--error {
  border-color: var(--fl-border-error);
}

.fl-select-trigger--error:hover:not(.fl-select-trigger--disabled) {
  border-color: var(--fl-border-error);
}

.fl-select-trigger--error:focus-visible:not(.fl-select-trigger--disabled),
.fl-select-trigger--error.fl-select-trigger--open:not(
    .fl-select-trigger--disabled
  ) {
  border-color: var(--fl-border-error);
  box-shadow: var(--fl-focus-ring-error);
}

.fl-select-trigger--disabled {
  background-color: var(--fl-bg-muted);
  opacity: 0.65;
  cursor: not-allowed;
}

.fl-select-trigger__affix {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
  flex-shrink: 0;
}

.fl-select-trigger__value {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fl-select-trigger__value--placeholder {
  color: var(--fl-fg-muted);
}

.fl-select-trigger__chevron {
  display: inline-flex;
  align-items: center;
  color: var(--fl-fg-muted);
  flex-shrink: 0;
  transition: transform var(--fl-transition-fast);
}

.fl-select-trigger__chevron--open {
  transform: rotate(180deg);
}

.fl-select-menu {
  z-index: 1000;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 4px;
  overflow-y: auto;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  box-shadow: var(--fl-shadow-popover);
}

.fl-select-menu--bottom {
  transform-origin: top center;
}

.fl-select-menu--top {
  transform-origin: bottom center;
}

.fl-select-option {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-3);
  min-height: 1.875rem;
  padding: 5px 8px;
  border-radius: var(--fl-radius-sm);
  font-size: 0.8125rem;
  line-height: 1.4;
  color: var(--fl-fg-primary);
  text-align: left;
  cursor: pointer;
  transition:
    background-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.fl-select-option--active:not(.fl-select-option--disabled) {
  background-color: var(--fl-bg-hover);
}

.fl-select-option--selected {
  background-color: var(--fl-bg-muted);
  font-weight: 500;
}

.fl-select-option--selected.fl-select-option--active:not(
    .fl-select-option--disabled
  ) {
  background-color: var(--fl-bg-hover);
}

.fl-select-option--disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.fl-select-option__label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fl-select-option__check {
  flex-shrink: 0;
  color: var(--fl-accent);
}

.fl-select-pop-enter-active,
.fl-select-pop-leave-active {
  transition:
    opacity 120ms cubic-bezier(0.2, 0, 0, 1),
    transform 120ms cubic-bezier(0.2, 0, 0, 1);
}

.fl-select-pop-enter-from,
.fl-select-pop-leave-to {
  opacity: 0;
  transform: translateY(-3px) scale(0.99);
}

.fl-select-menu--top.fl-select-pop-enter-from,
.fl-select-menu--top.fl-select-pop-leave-to {
  transform: translateY(3px) scale(0.99);
}

.fl-field__error {
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-error);
}

.fl-field__hint {
  font-size: 0.75rem;
  color: var(--fl-fg-muted);
}
</style>
