/**
 * 控制台持久化外壳（ConsoleLayout）与子路由视图之间的轻量通信上下文。
 * 用于向顶部操作栏投送页面操作按钮、同步动态页面标题以及共享退出登录状态。
 */

import {inject, provide, ref, type InjectionKey, type Ref} from 'vue';

export type ConsoleNavKey =
  'overview' | 'devices' | 'workflows' | 'variables' | 'settings';

export interface ConsoleShellContext {
  /** 顶部工具栏右侧操作区容器引用，供子页面通过 Teleport 挂载操作按钮。 */
  readonly topbarActionsTarget: Readonly<Ref<HTMLElement | null>>;
  /** 当前是否处于退出登录提交中。 */
  readonly loggingOut: Readonly<Ref<boolean>>;
  /** 由子页面动态覆盖顶部栏标题（传 null 时回退到路由 meta 默认标题）。 */
  readonly setPageTitle: (title: string | null) => void;
}

const CONSOLE_SHELL_KEY: InjectionKey<ConsoleShellContext> = Symbol(
  'flowloom-console-shell',
);

/** 由 ConsoleLayout 根外壳调用，向所有嵌套子路由提供外壳上下文。 */
export function provideConsoleShell(context: ConsoleShellContext): void {
  provide(CONSOLE_SHELL_KEY, context);
}

/** 由控制台子页面调用，获取顶部操作栏挂载目标与全局控制台状态。 */
export function useConsoleShell(): ConsoleShellContext {
  return inject(CONSOLE_SHELL_KEY, {
    topbarActionsTarget: ref<HTMLElement | null>(null),
    loggingOut: ref<boolean>(false),
    setPageTitle: () => {},
  });
}
