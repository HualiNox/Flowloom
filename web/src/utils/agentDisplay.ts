/**
 * Agent 设备展示字段的纯前端格式化辅助函数。
 */

import {AGENT_TRANSPORT, type AgentItem} from '@/api/agent/types';

/** 判定设备在线的心跳有效期（30 秒，对应 Daemon 10 秒心跳间隔的 3 倍容错窗口）。 */
export const AGENT_ONLINE_THRESHOLD_MS = 30_000;

const OS_DISPLAY_NAMES: Record<string, string> = {
  macos: 'macOS',
  darwin: 'macOS',
  ios: 'iOS',
  linux: 'Linux',
  windows: 'Windows',
  freebsd: 'FreeBSD',
  openbsd: 'OpenBSD',
  netbsd: 'NetBSD',
  ubuntu: 'Ubuntu',
  debian: 'Debian',
  fedora: 'Fedora',
  centos: 'CentOS',
  redhat: 'Red Hat',
  rhel: 'RHEL',
  opensuse: 'openSUSE',
  suse: 'SUSE',
  android: 'Android',
};

const BYTE_UNITS = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'] as const;

export interface FuzzyRelativeTimeLabels {
  readonly noActivity: string;
  readonly unknownTime: string;
  readonly fewSecondsAgo: string;
  readonly fewMinutesAgo: string;
}

/** 解析设备展示名称：优先使用主机名（hostname），缺失时返回回退文案。 */
export function resolveAgentDisplayName(
  agent: Pick<AgentItem, 'hostname'>,
  fallback: string,
): string {
  const hostname = agent.hostname?.trim();
  return hostname && hostname.length > 0 ? hostname : fallback;
}

/** 根据最近活跃时间判定设备当前是否在线。 */
export function isAgentOnline(
  lastHeartbeatAt: string | null | undefined,
  nowMs: number = Date.now(),
): boolean {
  if (!lastHeartbeatAt) {
    return false;
  }
  const heartbeatMs = Date.parse(lastHeartbeatAt);
  if (Number.isNaN(heartbeatMs)) {
    return false;
  }
  return nowMs - heartbeatMs <= AGENT_ONLINE_THRESHOLD_MS;
}

/** 结合服务端 WS 实时连接态与本地心跳时间窗口判定设备是否在线。 */
export function isAgentItemOnline(
  agent:
    | Pick<AgentItem, 'online' | 'transport' | 'lastHeartbeatAt'>
    | null
    | undefined,
  nowMs: number = Date.now(),
): boolean {
  if (!agent) {
    return false;
  }
  if (agent.transport === AGENT_TRANSPORT.WS) {
    return Boolean(agent.online);
  }
  if (typeof agent.online === 'boolean' && !agent.online) {
    return false;
  }
  return isAgentOnline(agent.lastHeartbeatAt, nowMs);
}

/** 将时间戳格式化为低频跳动的模糊相对时间（如 `几秒前`、`几分钟前`、`2小时前`）。 */
export function formatFuzzyRelativeTime(
  timestamp: string | null | undefined,
  locale: string,
  nowMs: number,
  labels: FuzzyRelativeTimeLabels,
): string {
  if (!timestamp) {
    return labels.noActivity;
  }
  const targetMs = Date.parse(timestamp);
  if (Number.isNaN(targetMs)) {
    return labels.unknownTime;
  }

  const diffSeconds = Math.max(0, Math.floor((nowMs - targetMs) / 1000));
  if (diffSeconds < 60) {
    return labels.fewSecondsAgo;
  }

  const diffMinutes = Math.floor(diffSeconds / 60);
  if (diffMinutes < 5) {
    return labels.fewMinutesAgo;
  }

  const rtf = new Intl.RelativeTimeFormat(locale, {
    numeric: 'always',
    style: locale.toLowerCase().startsWith('zh') ? 'short' : 'long',
  });

  if (diffMinutes < 60) {
    return rtf.format(-diffMinutes, 'minute');
  }

  const diffHours = Math.floor(diffMinutes / 60);
  if (diffHours < 24) {
    return rtf.format(-diffHours, 'hour');
  }

  const diffDays = Math.floor(diffHours / 24);
  if (diffDays < 30) {
    return rtf.format(-diffDays, 'day');
  }

  const diffMonths = Math.floor(diffDays / 30);
  if (diffMonths < 12) {
    return rtf.format(-diffMonths, 'month');
  }

  const diffYears = Math.floor(diffDays / 365);
  return rtf.format(-diffYears, 'year');
}

/** 将 Core 返回的逗号分隔 `tag` 字段拆分为去重后的标签列表。 */
export function parseAgentTags(rawTag: string | null | undefined): string[] {
  if (!rawTag) {
    return [];
  }
  const seen = new Set<string>();
  const tags: string[] = [];
  for (const part of rawTag.split(',')) {
    const trimmed = part.trim();
    if (trimmed && !seen.has(trimmed)) {
      seen.add(trimmed);
      tags.push(trimmed);
    }
  }
  return tags;
}

/** 格式化操作系统与 CPU 架构信息（如 `macOS / aarch64`）。 */
export function formatAgentPlatform(
  os: string | null | undefined,
  arch: string | null | undefined,
): string | null {
  const rawOs = os?.trim();
  const rawArch = arch?.trim();
  const formattedOs = rawOs
    ? (OS_DISPLAY_NAMES[rawOs.toLowerCase()] ?? rawOs)
    : null;

  if (formattedOs && rawArch) {
    return `${formattedOs} / ${rawArch}`;
  }
  return formattedOs || rawArch || null;
}

/** 格式化 Agent 客户端版本号，统一补全 `v` 前缀。 */
export function formatAgentVersion(
  version: string | null | undefined,
): string | null {
  const trimmed = version?.trim();
  if (!trimmed) {
    return null;
  }
  return /^v/i.test(trimmed) ? trimmed : `v${trimmed}`;
}

/** 将字节数格式化为易读容量字符串（采用 1024 进制，如 `16.0 GB`）。 */
export function formatByteSize(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes)) {
    return '0 B';
  }
  const safeBytes = Math.max(0, bytes);
  if (safeBytes < 1024) {
    return `${Math.round(safeBytes)} B`;
  }

  let value = safeBytes;
  let unitIndex = 0;
  while (value >= 1024 && unitIndex < BYTE_UNITS.length - 1) {
    value /= 1024;
    unitIndex += 1;
  }

  const formatted = value >= 100 ? value.toFixed(0) : value.toFixed(1);
  return `${formatted} ${BYTE_UNITS[unitIndex]}`;
}

/** 将每秒字节数格式化为网络速率字符串（如 `1.4 MB/s`）。 */
export function formatByteRate(
  bytesPerSecond: number | null | undefined,
): string {
  return `${formatByteSize(bytesPerSecond)}/s`;
}

/** 计算已用占总量的百分比（限制在 0~100 之间）。 */
export function calculateUsagePercent(
  used: number | null | undefined,
  total: number | null | undefined,
): number {
  if (
    used === null ||
    used === undefined ||
    total === null ||
    total === undefined ||
    !Number.isFinite(used) ||
    !Number.isFinite(total) ||
    total <= 0
  ) {
    return 0;
  }
  const ratio = (Math.max(0, used) / total) * 100;
  return Math.min(100, Math.max(0, ratio));
}

/** 格式化百分比数值（如 `24.5%`）。 */
export function formatPercent(percent: number | null | undefined): string {
  if (percent === null || percent === undefined || !Number.isFinite(percent)) {
    return '0.0%';
  }
  const clamped = Math.min(100, Math.max(0, percent));
  return `${clamped.toFixed(1)}%`;
}
