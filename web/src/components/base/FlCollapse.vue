<script setup lang="ts">
/**
 * 通用手风琴折叠动画容器组件。
 * 基于内容真实 scrollHeight 动态驱动高度与透明度过渡，展开完成后释放高度限制以自适应内部变化。
 */

interface FlCollapseProps {
  /** 是否处于展开状态。 */
  expanded: boolean;
  /** 可选内容区 DOM id，供外层无障碍 aria-controls 绑定。 */
  id?: string;
}

const props = withDefaults(defineProps<FlCollapseProps>(), {
  id: undefined,
});

function handleBeforeEnter(el: Element): void {
  const element = el as HTMLElement;
  element.style.height = '0';
  element.style.opacity = '0';
  element.style.overflow = 'hidden';
}

function handleEnter(el: Element): void {
  const element = el as HTMLElement;
  void element.offsetHeight;
  element.style.height = `${element.scrollHeight}px`;
  element.style.opacity = '1';
}

function handleAfterEnter(el: Element): void {
  const element = el as HTMLElement;
  element.style.height = '';
  element.style.opacity = '';
  element.style.overflow = '';
}

function handleBeforeLeave(el: Element): void {
  const element = el as HTMLElement;
  element.style.height = `${element.scrollHeight}px`;
  element.style.opacity = '1';
  element.style.overflow = 'hidden';
}

function handleLeave(el: Element): void {
  const element = el as HTMLElement;
  void element.offsetHeight;
  element.style.height = '0';
  element.style.opacity = '0';
}

function handleAfterLeave(el: Element): void {
  const element = el as HTMLElement;
  element.style.height = '';
  element.style.opacity = '';
  element.style.overflow = '';
}
</script>

<template>
  <Transition
    name="fl-collapse"
    @before-enter="handleBeforeEnter"
    @enter="handleEnter"
    @after-enter="handleAfterEnter"
    @before-leave="handleBeforeLeave"
    @leave="handleLeave"
    @after-leave="handleAfterLeave"
  >
    <div v-if="props.expanded" :id="props.id" class="fl-collapse">
      <slot />
    </div>
  </Transition>
</template>

<style scoped>
.fl-collapse {
  will-change: height, opacity;
}

.fl-collapse-enter-active,
.fl-collapse-leave-active {
  transition:
    height 260ms cubic-bezier(0.2, 0, 0, 1),
    opacity 200ms cubic-bezier(0.2, 0, 0, 1);
}
</style>
