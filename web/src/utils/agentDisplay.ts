/**
 * Agent 设备展示字段的纯前端格式化辅助函数。
 */

import type {AgentItem} from '@/api/agent/types';

/** 判定设备在线的心跳有效期（30 秒，对应 Daemon 10 秒心跳间隔的 3 倍容错窗口）。 */
export const AGENT_ONLINE_THRESHOLD_MS = 30_000;

const OS_DISPLAY_NAMES: Record<string, string> = {
  macos: 'macOS',
  darwin: 'macOS',
  linux: 'Linux',
  windows: 'Windows',
  freebsd: 'FreeBSD',
};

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
