/**
 * 控制台已注册 Agent 设备列表与详情的内存级 SWR（先展示缓存、后台静默刷新）缓存。
 * 避免在总览、设备列表与设备详情之间切换时反复出现整页 loading 闪烁。
 */

import {computed, ref} from 'vue';
import type {AgentItem} from '@/api/agent/types';

const cachedAgentList = ref<AgentItem[]>([]);
const hasLoadedAgentList = ref<boolean>(false);
const cachedAgentDetails = ref<Record<string, AgentItem>>({});

/** 清空内存中的所有设备缓存（在退出登录或本地会话失效时调用）。 */
export function clearAgentsCache(): void {
  cachedAgentList.value = [];
  hasLoadedAgentList.value = false;
  cachedAgentDetails.value = {};
}

/**
 * 访问与更新当前会话的设备列表及设备详情缓存。
 */
export function useAgentsCache() {
  function getCachedAgentDetail(agentId: string): AgentItem | null {
    if (!agentId) {
      return null;
    }
    return cachedAgentDetails.value[agentId] ?? null;
  }

  function cacheAgentList(items: readonly AgentItem[]): void {
    const nextList = [...items];
    const nextDetails = {...cachedAgentDetails.value};
    for (const item of nextList) {
      nextDetails[item.id] = item;
    }
    cachedAgentList.value = nextList;
    cachedAgentDetails.value = nextDetails;
    hasLoadedAgentList.value = true;
  }

  function cacheAgentDetail(item: AgentItem): void {
    cachedAgentDetails.value = {
      ...cachedAgentDetails.value,
      [item.id]: item,
    };

    if (!hasLoadedAgentList.value) {
      return;
    }

    const index = cachedAgentList.value.findIndex(
      (existing) => existing.id === item.id,
    );
    if (index !== -1) {
      const nextList = [...cachedAgentList.value];
      nextList[index] = item;
      cachedAgentList.value = nextList;
    }
  }

  /** 同步更新内存缓存中所有设备的默认执行标记，避免切换页面时展示过期状态。 */
  function setCachedDefaultAgent(
    defaultAgentId: string | null,
    updatedAgent?: AgentItem | null,
  ): void {
    const nextDetails: Record<string, AgentItem> = {};
    for (const [id, item] of Object.entries(cachedAgentDetails.value)) {
      nextDetails[id] = {
        ...item,
        isDefault: defaultAgentId !== null && id === defaultAgentId,
      };
    }
    if (updatedAgent) {
      nextDetails[updatedAgent.id] = {
        ...updatedAgent,
        isDefault: defaultAgentId === updatedAgent.id,
      };
    }
    cachedAgentDetails.value = nextDetails;

    if (hasLoadedAgentList.value) {
      cachedAgentList.value = cachedAgentList.value.map((item) => {
        if (updatedAgent && item.id === updatedAgent.id) {
          return {
            ...updatedAgent,
            isDefault: defaultAgentId === updatedAgent.id,
          };
        }
        return {
          ...item,
          isDefault: defaultAgentId !== null && item.id === defaultAgentId,
        };
      });
    }
  }

  function removeCachedAgent(agentId: string): void {
    if (!agentId) {
      return;
    }
    cachedAgentList.value = cachedAgentList.value.filter(
      (item) => item.id !== agentId,
    );
    if (agentId in cachedAgentDetails.value) {
      const nextDetails = {...cachedAgentDetails.value};
      delete nextDetails[agentId];
      cachedAgentDetails.value = nextDetails;
    }
  }

  return {
    cachedAgents: computed(() => cachedAgentList.value),
    hasLoadedList: computed(() => hasLoadedAgentList.value),
    getCachedAgentDetail,
    cacheAgentList,
    cacheAgentDetail,
    setCachedDefaultAgent,
    removeCachedAgent,
    clearAgentsCache,
  };
}
