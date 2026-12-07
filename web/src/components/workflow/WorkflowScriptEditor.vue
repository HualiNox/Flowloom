<script setup lang="ts">
/**
 * 基于 Monaco Editor 的 Flowloom TypeScript 脚本编辑器组件：
 * - 自动同步黑白极性主题（flowloom-light / flowloom-dark）；
 * - 注入 `execution`、`emitEvent`、`triggerTask` 与 `console` 类型声明；
 * - 暴露 `compileToJs()` 供工作流保存/运行前实时转译为 Core Rhino 沙箱可执行的 ES6 脚本。
 */

import * as monaco from 'monaco-editor';
import {
  computed,
  onBeforeUnmount,
  onMounted,
  ref,
  shallowRef,
  watch,
} from 'vue';
import {useTheme} from '@/composables/useTheme';
import {
  ensureMonacoSetup,
  transpileTypeScriptModel,
  type ScriptDiagnosticItem,
} from '@/utils/monacoSetup';

interface WorkflowScriptEditorProps {
  modelValue: string;
  modelKey?: string;
  readOnly?: boolean;
  height?: string;
  borderless?: boolean;
}

const props = withDefaults(defineProps<WorkflowScriptEditorProps>(), {
  modelKey: 'default',
  readOnly: false,
  height: '100%',
  borderless: false,
});

const emit = defineEmits<{
  'update:modelValue': [value: string];
  diagnostics: [items: ScriptDiagnosticItem[]];
}>();

const {isDark} = useTheme();
const containerRef = ref<HTMLDivElement | null>(null);
const editorInstance = shallowRef<monaco.editor.IStandaloneCodeEditor | null>(
  null,
);
const modelInstance = shallowRef<monaco.editor.ITextModel | null>(null);

let applyingExternalUpdate = false;
let markersSubscription: monaco.IDisposable | null = null;
let contentSubscription: monaco.IDisposable | null = null;

const monacoTheme = computed(() =>
  isDark.value ? 'flowloom-dark' : 'flowloom-light',
);

function syncDiagnosticsFromMarkers(): void {
  const model = modelInstance.value;
  if (!model) {
    return;
  }
  const markers = monaco.editor.getModelMarkers({resource: model.uri});
  const mapped: ScriptDiagnosticItem[] = markers
    .filter((m) => m.severity >= monaco.MarkerSeverity.Warning)
    .map((m) => ({
      severity:
        m.severity === monaco.MarkerSeverity.Error ? 'error' : 'warning',
      message: m.message,
      line: m.startLineNumber,
      column: m.startColumn,
    }));
  emit('diagnostics', mapped);
}

function attachModel(key: string, initialValue: string): monaco.editor.ITextModel {
  contentSubscription?.dispose();
  contentSubscription = null;
  markersSubscription?.dispose();
  markersSubscription = null;

  const previous = modelInstance.value;

  const uri = monaco.Uri.parse(
    `file:///workflows/${encodeURIComponent(key)}-${Date.now()}.ts`,
  );
  const model = monaco.editor.createModel(initialValue, 'typescript', uri);
  modelInstance.value = model;

  if (editorInstance.value) {
    editorInstance.value.setModel(model);
  }
  previous?.dispose();

  contentSubscription = model.onDidChangeContent(() => {
    if (applyingExternalUpdate) {
      return;
    }
    emit('update:modelValue', model.getValue());
  });

  markersSubscription = monaco.editor.onDidChangeMarkers((uris) => {
    if (uris.some((u) => u.toString() === model.uri.toString())) {
      syncDiagnosticsFromMarkers();
    }
  });

  emit('diagnostics', []);
  return model;
}

onMounted(() => {
  ensureMonacoSetup();
  if (!containerRef.value) {
    return;
  }

  const model = attachModel(props.modelKey, props.modelValue);

  const editor = monaco.editor.create(containerRef.value, {
    model,
    theme: monacoTheme.value,
    readOnly: props.readOnly,
    automaticLayout: true,
    minimap: {enabled: false},
    fontFamily:
      "'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace",
    fontSize: 14.5,
    lineHeight: 24,
    tabSize: 2,
    insertSpaces: true,
    scrollBeyondLastLine: false,
    padding: {top: 16, bottom: 16},
    renderLineHighlight: 'line',
    overviewRulerBorder: false,
    'semanticHighlighting.enabled': true,
    bracketPairColorization: {enabled: true},
    guides: {
      indentation: true,
      bracketPairs: 'active',
    },
    scrollbar: {
      verticalScrollbarSize: 8,
      horizontalScrollbarSize: 8,
    },
  });
  editorInstance.value = editor;
});

watch(monacoTheme, (nextTheme) => {
  monaco.editor.setTheme(nextTheme);
});

watch(
  () => props.readOnly,
  (readOnly) => {
    editorInstance.value?.updateOptions({readOnly});
  },
);

watch(
  () => props.modelKey,
  (nextKey) => {
    if (!editorInstance.value) {
      return;
    }
    attachModel(nextKey, props.modelValue);
  },
);

watch(
  () => props.modelValue,
  (nextValue) => {
    const model = modelInstance.value;
    if (!model || model.getValue() === nextValue) {
      return;
    }
    applyingExternalUpdate = true;
    try {
      model.setValue(nextValue);
    } finally {
      applyingExternalUpdate = false;
    }
  },
);

onBeforeUnmount(() => {
  contentSubscription?.dispose();
  contentSubscription = null;
  markersSubscription?.dispose();
  markersSubscription = null;
  editorInstance.value?.dispose();
  editorInstance.value = null;
  modelInstance.value?.dispose();
  modelInstance.value = null;
});

async function compileToJs(): Promise<{
  js: string;
  diagnostics: ScriptDiagnosticItem[];
}> {
  const model = modelInstance.value;
  if (!model) {
    return {js: props.modelValue, diagnostics: []};
  }
  return transpileTypeScriptModel(model);
}

function revealLine(lineNumber: number): void {
  const editor = editorInstance.value;
  if (!editor) {
    return;
  }
  const safeLine = Math.max(1, lineNumber);
  editor.revealLineInCenter(safeLine);
  editor.setPosition({lineNumber: safeLine, column: 1});
  editor.focus();
}

defineExpose({
  compileToJs,
  revealLine,
});
</script>

<template>
  <div
    :class="['wf-editor', {'wf-editor--borderless': props.borderless}]"
    :style="{height: props.height}"
  >
    <div ref="containerRef" class="wf-editor__canvas" />
  </div>
</template>

<style scoped>
.wf-editor {
  width: 100%;
  min-height: 0;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-surface);
  overflow: hidden;
  transition: border-color var(--fl-transition-fast);
}

.wf-editor:focus-within {
  border-color: var(--fl-border-strong);
}

.wf-editor--borderless {
  border: none;
  border-radius: 0;
}

.wf-editor__canvas {
  width: 100%;
  height: 100%;
}
</style>
