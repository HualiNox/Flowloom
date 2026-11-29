<script setup lang="ts">
/**
 * 根组件，负责承载当前匹配的路由视图与页面切换过渡动画。
 */
</script>

<template>
  <RouterView v-slot="{Component}">
    <Transition name="fl-fade-slide" mode="out-in">
      <component :is="Component" />
    </Transition>
  </RouterView>
</template>
