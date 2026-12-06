<script setup lang="ts">
/**
 * 控制台环境变量管理视图。
 * 统一维护实例级全局环境变量，所有工作流构建默认继承并可按工作流覆盖。
 */

import VariablesManager from '@/components/workflow/VariablesManager.vue';
</script>

<template>
  <div class="variables-view">
    <VariablesManager scope-type="GLOBAL" />
  </div>
</template>

<style scoped>
.variables-view {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}
</style>
