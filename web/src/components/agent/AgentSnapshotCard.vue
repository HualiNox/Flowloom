<script setup lang="ts">
/**
 * 已注册 Agent 系统运行状态快照卡片组件。
 * 展示最新心跳携带的 CPU、内存、存储、系统进程数与网络收发速率/累计流量。
 */

import {
  Activity,
  ArrowDown,
  ArrowUp,
  Cpu,
  HardDrive,
  MemoryStick,
} from '@lucide/vue';
import {computed} from 'vue';
import {useI18n} from 'vue-i18n';
import type {AgentSnapshot} from '@/api/agent/types';
import FlCard from '@/components/base/FlCard.vue';
import {
  calculateUsagePercent,
  formatByteRate,
  formatByteSize,
  formatPercent,
} from '@/utils/agentDisplay';

interface AgentSnapshotCardProps {
  /** Agent 最新一次心跳携带的系统运行态快照。 */
  snapshot: AgentSnapshot | null;
}

const props = defineProps<AgentSnapshotCardProps>();

const {t} = useI18n();

const cpuPercent = computed<number>(() => {
  const value = props.snapshot?.cpuUsagePercent ?? 0;
  return Number.isFinite(value) ? Math.min(100, Math.max(0, value)) : 0;
});

const memoryPercent = computed<number>(() =>
  calculateUsagePercent(
    props.snapshot?.memoryUsedBytes,
    props.snapshot?.memoryTotalBytes,
  ),
);

const diskPercent = computed<number>(() =>
  calculateUsagePercent(
    props.snapshot?.diskUsedBytes,
    props.snapshot?.diskTotalBytes,
  ),
);
</script>

<template>
  <FlCard padding="md" :elevated="false">
    <div class="agent-snapshot">
      <div class="agent-snapshot__header">
        <span class="agent-snapshot__title">
          {{ t('deviceDetail.snapshot.title') }}
        </span>
      </div>

      <div v-if="snapshot" class="agent-snapshot__content">
        <div class="agent-snapshot__meters">
          <div class="agent-snapshot__card">
            <div class="agent-snapshot__card-top">
              <span class="agent-snapshot__card-label">
                <Cpu :size="14" aria-hidden="true" />
                <span>{{ t('deviceDetail.snapshot.cpuLabel') }}</span>
              </span>
              <span class="agent-snapshot__card-value">
                {{ formatPercent(cpuPercent) }}
              </span>
            </div>
            <div class="agent-snapshot__bar" aria-hidden="true">
              <div
                class="agent-snapshot__bar-fill"
                :style="{width: `${cpuPercent}%`}"
              />
            </div>
          </div>

          <div class="agent-snapshot__card">
            <div class="agent-snapshot__card-top">
              <span class="agent-snapshot__card-label">
                <MemoryStick :size="14" aria-hidden="true" />
                <span>{{ t('deviceDetail.snapshot.memoryLabel') }}</span>
              </span>
              <span class="agent-snapshot__card-value">
                {{ formatPercent(memoryPercent) }}
              </span>
            </div>
            <div class="agent-snapshot__bar" aria-hidden="true">
              <div
                class="agent-snapshot__bar-fill"
                :style="{width: `${memoryPercent}%`}"
              />
            </div>
            <span class="agent-snapshot__card-sub">
              {{
                t('deviceDetail.snapshot.usedOfTotal', {
                  used: formatByteSize(snapshot.memoryUsedBytes),
                  total: formatByteSize(snapshot.memoryTotalBytes),
                })
              }}
            </span>
          </div>

          <div class="agent-snapshot__card">
            <div class="agent-snapshot__card-top">
              <span class="agent-snapshot__card-label">
                <HardDrive :size="14" aria-hidden="true" />
                <span>{{ t('deviceDetail.snapshot.diskLabel') }}</span>
              </span>
              <span class="agent-snapshot__card-value">
                {{ formatPercent(diskPercent) }}
              </span>
            </div>
            <div class="agent-snapshot__bar" aria-hidden="true">
              <div
                class="agent-snapshot__bar-fill"
                :style="{width: `${diskPercent}%`}"
              />
            </div>
            <span class="agent-snapshot__card-sub">
              {{
                t('deviceDetail.snapshot.usedOfTotal', {
                  used: formatByteSize(snapshot.diskUsedBytes),
                  total: formatByteSize(snapshot.diskTotalBytes),
                })
              }}
            </span>
          </div>
        </div>

        <div class="agent-snapshot__stats">
          <div class="agent-snapshot__stat">
            <span class="agent-snapshot__stat-label">
              <Activity :size="13" aria-hidden="true" />
              <span>{{ t('deviceDetail.snapshot.processesLabel') }}</span>
            </span>
            <span class="agent-snapshot__stat-value">
              {{
                t('deviceDetail.snapshot.processCountValue', {
                  count: snapshot.processCount,
                })
              }}
            </span>
          </div>

          <div class="agent-snapshot__stat">
            <span class="agent-snapshot__stat-label">
              <ArrowDown :size="13" aria-hidden="true" />
              <span>{{ t('deviceDetail.snapshot.networkRxLabel') }}</span>
            </span>
            <span class="agent-snapshot__stat-value">
              {{ formatByteRate(snapshot.networkRxRateBps) }}
            </span>
            <span class="agent-snapshot__stat-sub">
              {{
                t('deviceDetail.snapshot.networkTotal', {
                  total: formatByteSize(snapshot.networkRxBytes),
                })
              }}
            </span>
          </div>

          <div class="agent-snapshot__stat">
            <span class="agent-snapshot__stat-label">
              <ArrowUp :size="13" aria-hidden="true" />
              <span>{{ t('deviceDetail.snapshot.networkTxLabel') }}</span>
            </span>
            <span class="agent-snapshot__stat-value">
              {{ formatByteRate(snapshot.networkTxRateBps) }}
            </span>
            <span class="agent-snapshot__stat-sub">
              {{
                t('deviceDetail.snapshot.networkTotal', {
                  total: formatByteSize(snapshot.networkTxBytes),
                })
              }}
            </span>
          </div>
        </div>
      </div>

      <p v-else class="agent-snapshot__empty">
        {{ t('deviceDetail.snapshot.empty') }}
      </p>
    </div>
  </FlCard>
</template>

<style scoped>
.agent-snapshot {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.agent-snapshot__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--fl-space-2);
}

.agent-snapshot__title {
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-muted);
}

.agent-snapshot__content {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.agent-snapshot__meters {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--fl-space-3);
}

.agent-snapshot__card {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-2);
  padding: var(--fl-space-4);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.agent-snapshot__card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--fl-space-2);
}

.agent-snapshot__card-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.78125rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.agent-snapshot__card-value {
  font-family: var(--fl-font-mono);
  font-size: 0.84375rem;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--fl-fg-primary);
}

.agent-snapshot__bar {
  width: 100%;
  height: 4px;
  border-radius: 2px;
  background-color: var(--fl-bg-muted);
  overflow: hidden;
}

.agent-snapshot__bar-fill {
  height: 100%;
  border-radius: var(--fl-radius-full);
  background-color: var(--fl-fg-primary);
  transition: width var(--fl-transition-base);
}

.agent-snapshot__card-sub {
  font-family: var(--fl-font-mono);
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
}

.agent-snapshot__stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--fl-space-3);
}

.agent-snapshot__stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: var(--fl-space-3) var(--fl-space-4);
  border-radius: var(--fl-radius-md);
  border: 1px solid var(--fl-border-subtle);
  background-color: var(--fl-bg-subtle);
}

.agent-snapshot__stat-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.75rem;
  font-weight: 500;
  color: var(--fl-fg-secondary);
}

.agent-snapshot__stat-value {
  font-family: var(--fl-font-mono);
  font-size: 0.875rem;
  font-weight: 600;
  color: var(--fl-fg-primary);
}

.agent-snapshot__stat-sub {
  font-family: var(--fl-font-mono);
  font-size: 0.71875rem;
  color: var(--fl-fg-muted);
}

.agent-snapshot__empty {
  font-size: 0.8125rem;
  color: var(--fl-fg-muted);
}
</style>
