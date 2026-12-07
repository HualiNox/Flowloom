<script setup lang="ts">
/**
 * 设备远程登录终端卡片组件。
 * 基于 @xterm/xterm 与 Core `/api/v1/agents/{agentId}/terminal/ws` 中继建立加密 PTY 会话，
 * 始终先呈现在目标操作系统中原生认证的登录提示，Agent 不会跳过任何系统身份验证。
 */

import '@xterm/xterm/css/xterm.css';

import {FitAddon} from '@xterm/addon-fit';
import {Terminal} from '@xterm/xterm';
import {
  Eraser,
  LoaderCircle,
  Maximize2,
  Minimize2,
  PlugZap,
  PowerOff,
  Terminal as TerminalIcon,
} from '@lucide/vue';
import {computed, nextTick, onMounted, onUnmounted, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import {AGENT_ERROR_CODE} from '@/api/agent/errorCodes';
import {AGENT_TRANSPORT, type AgentTransport} from '@/api/agent/types';
import {createWsTicket} from '@/api/auth/authApi';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import {ApiRequestError, resolveApiPath} from '@/api/common/httpClient';
import FlAlert from '@/components/base/FlAlert.vue';
import FlBadge from '@/components/base/FlBadge.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';

interface AgentTerminalCardProps {
  agentId: string;
  online: boolean;
  transport?: AgentTransport;
}

type TerminalConnectionState =
  | 'idle'
  | 'connecting'
  | 'connected'
  | 'closed'
  | 'error';

interface TerminalServerFrame {
  type: string;
  sessionId?: string;
  dataB64?: string;
  code?: string;
  message?: string;
  exitCode?: number | null;
  reason?: string;
}

const WS_PING_INTERVAL_MS = 25000;
const DEFAULT_COLS = 100;
const DEFAULT_ROWS = 30;

const props = defineProps<AgentTerminalCardProps>();

const {t} = useI18n();

const terminalContainerRef = ref<HTMLElement | null>(null);
const connectionState = ref<TerminalConnectionState>('idle');
const hasStarted = ref<boolean>(false);
const isFullscreen = ref<boolean>(false);
const errorMessage = ref<string | null>(null);

const utf8Encoder = new TextEncoder();

let terminal: Terminal | null = null;
let fitAddon: FitAddon | null = null;
let resizeObserver: ResizeObserver | null = null;
let socket: WebSocket | null = null;
let ticketController: AbortController | null = null;
let pingTimer: ReturnType<typeof setInterval> | null = null;
let manualClose = false;
let terminalErrorReceived = false;
let lastSentCols = 0;
let lastSentRows = 0;

const canConnect = computed<boolean>(
  () => props.online && props.transport === AGENT_TRANSPORT.WS,
);

const isConnected = computed<boolean>(
  () => connectionState.value === 'connected',
);
const isConnecting = computed<boolean>(
  () => connectionState.value === 'connecting',
);

const statusBadgeVariant = computed<'solid' | 'outline' | 'muted'>(() => {
  if (connectionState.value === 'connected') {
    return 'solid';
  }
  if (connectionState.value === 'connecting') {
    return 'outline';
  }
  return 'muted';
});

const statusLabel = computed<string>(() =>
  t(`deviceDetail.terminal.status.${connectionState.value}`),
);

const availabilityNotice = computed<string | null>(() => {
  if (isConnected.value || isConnecting.value || canConnect.value) {
    return null;
  }
  if (!props.online) {
    return t('deviceDetail.terminal.offlineNotice');
  }
  return t('deviceDetail.terminal.wsRequiredNotice');
});

function decodeBase64ToBytes(b64: string): Uint8Array {
  const binary = atob(b64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function encodeStringToBase64(text: string): string {
  const bytes = utf8Encoder.encode(text);
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) {
    binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  }
  return btoa(binary);
}

function resolveTerminalWsUrl(
  cols: number,
  rows: number,
  ticket: string,
): string {
  const path = resolveApiPath(
    `/api/v1/agents/${encodeURIComponent(props.agentId)}/terminal/ws?cols=${cols}&rows=${rows}&ticket=${encodeURIComponent(ticket)}`,
  );
  if (/^https?:\/\//i.test(path)) {
    return path.replace(/^http/i, 'ws');
  }
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  return `${protocol}//${window.location.host}${path}`;
}

function mapTerminalError(code?: string, fallback?: string): string {
  if (code === AGENT_ERROR_CODE.AGENT_OFFLINE) {
    return t('deviceDetail.terminal.errors.AGENT_OFFLINE');
  }
  if (code === AGENT_ERROR_CODE.TERMINAL_SESSION_LIMIT) {
    return t('deviceDetail.terminal.errors.TERMINAL_SESSION_LIMIT');
  }
  if (code === AGENT_ERROR_CODE.TERMINAL_OPEN_TIMEOUT) {
    return t('deviceDetail.terminal.errors.TERMINAL_OPEN_TIMEOUT');
  }
  if (code === AGENT_ERROR_CODE.TERMINAL_UNAVAILABLE) {
    return t('deviceDetail.terminal.errors.TERMINAL_UNAVAILABLE');
  }
  if (code === AGENT_ERROR_CODE.AGENT_NOT_FOUND) {
    return t('devices.errors.AGENT_NOT_FOUND');
  }
  if (code === AUTH_ERROR_CODE.UNAUTHORIZED) {
    return t('deviceDetail.terminal.errors.UNAUTHORIZED');
  }
  if (fallback && fallback.trim().length > 0) {
    return fallback;
  }
  return t('deviceDetail.terminal.errors.UNKNOWN');
}

function stopPingTimer(): void {
  if (pingTimer !== null) {
    clearInterval(pingTimer);
    pingTimer = null;
  }
}

function startPingTimer(): void {
  stopPingTimer();
  pingTimer = setInterval(() => {
    if (socket && socket.readyState === WebSocket.OPEN && isConnected.value) {
      socket.send(JSON.stringify({type: 'ping'}));
    }
  }, WS_PING_INTERVAL_MS);
}

function sendResizeFrame(cols: number, rows: number): void {
  if (
    !socket ||
    socket.readyState !== WebSocket.OPEN ||
    !isConnected.value ||
    (cols === lastSentCols && rows === lastSentRows)
  ) {
    return;
  }
  lastSentCols = cols;
  lastSentRows = rows;
  socket.send(
    JSON.stringify({
      type: 'resize',
      cols,
      rows,
    }),
  );
}

function fitTerminal(sendResize = true): {cols: number; rows: number} {
  if (!terminal || !fitAddon || !terminalContainerRef.value) {
    return {cols: DEFAULT_COLS, rows: DEFAULT_ROWS};
  }
  const rect = terminalContainerRef.value.getBoundingClientRect();
  if (rect.width < 40 || rect.height < 40) {
    return {
      cols: terminal.cols || DEFAULT_COLS,
      rows: terminal.rows || DEFAULT_ROWS,
    };
  }
  fitAddon.fit();
  const cols = Math.max(10, Math.min(500, terminal.cols || DEFAULT_COLS));
  const rows = Math.max(4, Math.min(200, terminal.rows || DEFAULT_ROWS));
  if (sendResize) {
    sendResizeFrame(cols, rows);
  }
  return {cols, rows};
}

function ensureTerminalInstance(): Terminal {
  if (terminal) {
    return terminal;
  }
  const instance = new Terminal({
    cursorBlink: true,
    convertEol: false,
    disableStdin: true,
    scrollback: 5000,
    fontFamily:
      "'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace",
    fontSize: 14,
    lineHeight: 1.35,
    theme: {
      background: '#09090b',
      foreground: '#fafafa',
      cursor: '#fafafa',
      cursorAccent: '#09090b',
      selectionBackground: 'rgba(250, 250, 250, 0.22)',
      black: '#27272a',
      red: '#f87171',
      green: '#4ade80',
      yellow: '#facc15',
      blue: '#60a5fa',
      magenta: '#c084fc',
      cyan: '#22d3ee',
      white: '#fafafa',
      brightBlack: '#71717a',
      brightRed: '#fca5a5',
      brightGreen: '#86efac',
      brightYellow: '#fde047',
      brightBlue: '#93c5fd',
      brightMagenta: '#d8b4fe',
      brightCyan: '#67e8f9',
      brightWhite: '#ffffff',
    },
  });

  const fit = new FitAddon();
  instance.loadAddon(fit);
  instance.attachCustomKeyEventHandler((event) => {
    const key = event.key.toLowerCase();
    // Ctrl+Shift+C 复制选中文本；普通 Ctrl+C 始终保留为透传终端中断符 (0x03)
    if (
      event.ctrlKey &&
      event.shiftKey &&
      !event.altKey &&
      !event.metaKey &&
      key === 'c'
    ) {
      if (event.type === 'keydown' && instance.hasSelection()) {
        void navigator.clipboard?.writeText(instance.getSelection());
      }
      return false;
    }
    // Ctrl+V / Ctrl+Shift+V 交由浏览器触发 textarea paste 事件完成粘贴
    if (event.ctrlKey && !event.altKey && !event.metaKey && key === 'v') {
      return false;
    }
    return true;
  });
  instance.onData((data) => {
    if (!socket || socket.readyState !== WebSocket.OPEN || !isConnected.value) {
      return;
    }
    if (!data) {
      return;
    }
    socket.send(
      JSON.stringify({
        type: 'input',
        dataB64: encodeStringToBase64(data),
      }),
    );
  });

  if (terminalContainerRef.value) {
    instance.open(terminalContainerRef.value);
    fit.fit();
  }

  if (terminalContainerRef.value && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      fitTerminal(true);
    });
    resizeObserver.observe(terminalContainerRef.value);
  }

  terminal = instance;
  fitAddon = fit;
  return instance;
}

function closeSocketQuietly(): void {
  stopPingTimer();
  if (ticketController) {
    ticketController.abort();
    ticketController = null;
  }
  const active = socket;
  socket = null;
  if (!active) {
    return;
  }
  active.onopen = null;
  active.onmessage = null;
  active.onerror = null;
  active.onclose = null;
  if (
    active.readyState === WebSocket.OPEN ||
    active.readyState === WebSocket.CONNECTING
  ) {
    try {
      active.close(1000, 'client_closed');
    } catch {
      // 忽略关闭瞬间的状态异常
    }
  }
}

function disconnectTerminal(resetState = false): void {
  manualClose = true;
  closeSocketQuietly();
  if (terminal) {
    terminal.options.disableStdin = true;
  }
  if (resetState) {
    connectionState.value = 'idle';
    errorMessage.value = null;
    hasStarted.value = false;
    terminal?.reset();
    return;
  }
  if (
    connectionState.value === 'connected' ||
    connectionState.value === 'connecting'
  ) {
    connectionState.value = 'closed';
    terminal?.writeln(`\r\n[${t('deviceDetail.terminal.disconnectedNotice')}]`);
  }
}

async function connectTerminal(): Promise<void> {
  if (!props.agentId || !canConnect.value || isConnecting.value) {
    return;
  }

  closeSocketQuietly();
  errorMessage.value = null;
  manualClose = false;
  terminalErrorReceived = false;
  lastSentCols = 0;
  lastSentRows = 0;
  hasStarted.value = true;
  connectionState.value = 'connecting';

  const instance = ensureTerminalInstance();
  instance.options.disableStdin = true;
  instance.reset();
  await nextTick();
  const {cols, rows} = fitTerminal(false);

  const controller = new AbortController();
  ticketController = controller;
  let ticket: string;
  try {
    ticket = await createWsTicket(controller.signal);
  } catch (error) {
    if (controller.signal.aborted || manualClose) {
      return;
    }
    if (error instanceof ApiRequestError) {
      errorMessage.value = error.isNetworkError
        ? t('deviceDetail.terminal.errors.WS_FAILED')
        : mapTerminalError(error.code, error.message);
    } else {
      errorMessage.value = t('deviceDetail.terminal.errors.WS_FAILED');
    }
    connectionState.value = 'error';
    return;
  } finally {
    if (ticketController === controller) {
      ticketController = null;
    }
  }

  if (manualClose || connectionState.value !== 'connecting') {
    return;
  }

  const wsUrl = resolveTerminalWsUrl(cols, rows, ticket);
  const ws = new WebSocket(wsUrl);
  socket = ws;

  ws.onmessage = (event) => {
    if (socket !== ws || typeof event.data !== 'string') {
      return;
    }
    let frame: TerminalServerFrame;
    try {
      frame = JSON.parse(event.data) as TerminalServerFrame;
    } catch {
      return;
    }

    if (frame.type === 'ready') {
      connectionState.value = 'connected';
      errorMessage.value = null;
      instance.options.disableStdin = false;
      const fitted = fitTerminal(false);
      sendResizeFrame(fitted.cols, fitted.rows);
      startPingTimer();
      instance.focus();
      return;
    }

    if (frame.type === 'output' && frame.dataB64) {
      try {
        instance.write(decodeBase64ToBytes(frame.dataB64));
      } catch {
        // 忽略损坏的 Base64 输出分片
      }
      return;
    }

    if (frame.type === 'error') {
      terminalErrorReceived = true;
      const msg = mapTerminalError(frame.code, frame.message);
      errorMessage.value = msg;
      connectionState.value = 'error';
      instance.options.disableStdin = true;
      stopPingTimer();
      instance.writeln(`\r\n[Error: ${msg}]`);
      return;
    }

    if (frame.type === 'closed') {
      stopPingTimer();
      instance.options.disableStdin = true;
      connectionState.value = 'closed';
      const suffix =
        typeof frame.exitCode === 'number'
          ? t('deviceDetail.terminal.exitedWithCode', {code: frame.exitCode})
          : t('deviceDetail.terminal.sessionEnded');
      instance.writeln(`\r\n[${suffix}]`);
    }
  };

  ws.onerror = () => {
    if (socket !== ws) {
      return;
    }
    if (!terminalErrorReceived && !manualClose) {
      errorMessage.value = t('deviceDetail.terminal.errors.WS_FAILED');
      connectionState.value = 'error';
    }
  };

  ws.onclose = (event) => {
    if (socket !== ws) {
      return;
    }
    socket = null;
    stopPingTimer();
    instance.options.disableStdin = true;

    if (
      manualClose ||
      terminalErrorReceived ||
      connectionState.value === 'closed'
    ) {
      return;
    }

    if (event.code === 4401) {
      errorMessage.value = t('deviceDetail.terminal.errors.UNAUTHORIZED');
      connectionState.value = 'error';
    } else if (event.code === 4409) {
      errorMessage.value = t('deviceDetail.terminal.errors.AGENT_OFFLINE');
      connectionState.value = 'error';
    } else if (event.code === 4504) {
      errorMessage.value = t(
        'deviceDetail.terminal.errors.TERMINAL_OPEN_TIMEOUT',
      );
      connectionState.value = 'error';
    } else if (event.code !== 1000 && connectionState.value === 'connecting') {
      errorMessage.value = t('deviceDetail.terminal.errors.WS_FAILED');
      connectionState.value = 'error';
    } else {
      connectionState.value = 'closed';
    }
  };
}

function clearTerminal(): void {
  terminal?.clear();
  terminal?.focus();
}

async function toggleFullscreen(): Promise<void> {
  isFullscreen.value = !isFullscreen.value;
  await nextTick();
  fitTerminal(true);
  terminal?.focus();
}

watch(
  () => props.agentId,
  () => {
    isFullscreen.value = false;
    disconnectTerminal(true);
  },
);

onMounted(() => {
  ensureTerminalInstance();
});

onUnmounted(() => {
  closeSocketQuietly();
  if (resizeObserver) {
    resizeObserver.disconnect();
    resizeObserver = null;
  }
  if (terminal) {
    terminal.dispose();
    terminal = null;
  }
  fitAddon = null;
});
</script>

<template>
  <FlCard
    padding="md"
    :elevated="false"
    :class="[
      'agent-terminal-card',
      {'agent-terminal-card--fullscreen': isFullscreen},
    ]"
  >
    <div class="agent-terminal">
      <div class="agent-terminal__header">
        <div class="agent-terminal__title-group">
          <span class="agent-terminal__title">
            {{ t('deviceDetail.terminal.title') }}
          </span>
          <FlBadge :variant="statusBadgeVariant">
            <span
              :class="[
                'agent-terminal__status-dot',
                {
                  'agent-terminal__status-dot--connected': isConnected,
                  'agent-terminal__status-dot--connecting': isConnecting,
                },
              ]"
              aria-hidden="true"
            />
            <span>{{ statusLabel }}</span>
          </FlBadge>
        </div>

        <div class="agent-terminal__actions">
          <FlButton
            v-if="hasStarted"
            variant="ghost"
            size="sm"
            @click="clearTerminal"
          >
            <Eraser :size="14" aria-hidden="true" />
            <span>{{ t('deviceDetail.terminal.clearAction') }}</span>
          </FlButton>

          <FlButton variant="ghost" size="sm" @click="toggleFullscreen">
            <Minimize2 v-if="isFullscreen" :size="14" aria-hidden="true" />
            <Maximize2 v-else :size="14" aria-hidden="true" />
            <span>
              {{
                isFullscreen
                  ? t('deviceDetail.terminal.exitFullscreen')
                  : t('deviceDetail.terminal.fullscreen')
              }}
            </span>
          </FlButton>

          <FlButton
            v-if="isConnected || isConnecting"
            variant="secondary"
            size="sm"
            @click="disconnectTerminal(false)"
          >
            <PowerOff :size="14" aria-hidden="true" />
            <span>{{ t('deviceDetail.terminal.disconnectAction') }}</span>
          </FlButton>

          <FlButton
            v-else
            variant="primary"
            size="sm"
            :disabled="!canConnect"
            @click="connectTerminal"
          >
            <PlugZap :size="14" aria-hidden="true" />
            <span>
              {{
                hasStarted
                  ? t('deviceDetail.terminal.reconnectAction')
                  : t('deviceDetail.terminal.connectAction')
              }}
            </span>
          </FlButton>
        </div>
      </div>

      <Transition name="fl-fade-slide">
        <FlAlert v-if="errorMessage" variant="error">
          {{ errorMessage }}
        </FlAlert>
      </Transition>

      <Transition name="fl-fade-slide">
        <FlAlert v-if="availabilityNotice" variant="info">
          {{ availabilityNotice }}
        </FlAlert>
      </Transition>

      <div class="agent-terminal__viewport-wrap">
        <div
          ref="terminalContainerRef"
          class="agent-terminal__viewport"
          @click="terminal?.focus()"
        />

        <div v-if="!hasStarted" class="agent-terminal__overlay">
          <div class="agent-terminal__overlay-emblem" aria-hidden="true">
            <TerminalIcon :size="20" />
          </div>
          <h3 class="agent-terminal__overlay-title">
            {{ t('deviceDetail.terminal.idleTitle') }}
          </h3>
          <p class="agent-terminal__overlay-description">
            {{ t('deviceDetail.terminal.idleDescription') }}
          </p>
          <FlButton
            variant="primary"
            size="md"
            :disabled="!canConnect"
            @click="connectTerminal"
          >
            <PlugZap :size="15" aria-hidden="true" />
            <span>{{ t('deviceDetail.terminal.connectAction') }}</span>
          </FlButton>
        </div>

        <div v-else-if="isConnecting" class="agent-terminal__connecting-pill">
          <LoaderCircle class="agent-terminal__spinner" :size="14" />
          <span>{{ t('deviceDetail.terminal.status.connecting') }}</span>
        </div>
      </div>
    </div>
  </FlCard>
</template>

<style scoped>
.agent-terminal-card--fullscreen {
  position: fixed;
  inset: var(--fl-space-4);
  z-index: 100;
  display: flex;
  flex-direction: column;
  box-shadow: var(--fl-shadow-card);
}

.agent-terminal-card--fullscreen :deep(.fl-card__body),
.agent-terminal-card--fullscreen .agent-terminal {
  height: 100%;
}

.agent-terminal {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-3);
}

.agent-terminal__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--fl-space-3);
}

.agent-terminal__title-group {
  display: inline-flex;
  align-items: center;
  gap: var(--fl-space-3);
}

.agent-terminal__title {
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.agent-terminal__actions {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.agent-terminal__status-dot {
  width: 7px;
  height: 7px;
  border-radius: var(--fl-radius-full);
  background-color: currentColor;
  opacity: 0.6;
}

.agent-terminal__status-dot--connected {
  background-color: #22c55e;
  opacity: 1;
}

.agent-terminal__status-dot--connecting {
  background-color: #f59e0b;
  opacity: 1;
}

.agent-terminal__viewport-wrap {
  position: relative;
  flex: 1 1 auto;
  min-height: 400px;
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-default);
  background-color: #09090b;
  overflow: hidden;
  padding: var(--fl-space-3);
}

.agent-terminal-card--fullscreen .agent-terminal__viewport-wrap {
  min-height: 0;
}

.agent-terminal__viewport {
  width: 100%;
  height: 100%;
  min-height: 376px;
}

.agent-terminal-card--fullscreen .agent-terminal__viewport {
  min-height: 0;
}

.agent-terminal__viewport :deep(.xterm) {
  height: 100%;
}

.agent-terminal__overlay {
  position: absolute;
  inset: 0;
  background-color: rgba(9, 9, 11, 0.92);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: var(--fl-space-6);
  gap: var(--fl-space-3);
}

.agent-terminal__overlay-emblem {
  width: 44px;
  height: 2.75rem;
  border-radius: var(--fl-radius-md);
  border: 1px solid #27272a;
  background-color: #141417;
  color: #fafafa;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.agent-terminal__overlay-title {
  font-size: 0.9375rem;
  font-weight: 600;
  color: #fafafa;
}

.agent-terminal__overlay-description {
  max-width: 460px;
  font-size: 0.8125rem;
  line-height: 1.6;
  color: #a1a1aa;
}

.agent-terminal__connecting-pill {
  position: absolute;
  top: var(--fl-space-3);
  right: var(--fl-space-3);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: var(--fl-radius-full);
  border: 1px solid #27272a;
  background-color: rgba(20, 20, 23, 0.9);
  color: #fafafa;
  font-size: 0.75rem;
}

.agent-terminal__spinner {
  animation: agent-terminal-spin 0.8s linear infinite;
}

@keyframes agent-terminal-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
