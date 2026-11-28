/**
 * 黑白主题极性（浅色 / 深色）状态管理组合式函数。
 * 使用模块级响应式状态保证跨组件共享，并通过 `data-theme` 属性驱动 CSS 变量切换。
 */

import {computed, ref} from 'vue';

/** 支持的黑白极性主题模式。 */
export const THEME_POLARITY = {
  LIGHT: 'light',
  DARK: 'dark',
} as const;

export type ThemePolarity =
  (typeof THEME_POLARITY)[keyof typeof THEME_POLARITY];

const STORAGE_KEY = 'flowloom.theme';

/**
 * 解析初始主题极性；若用户未显式保存偏好，则默认使用白底黑字浅色主题。
 */
function detectInitialTheme(): ThemePolarity {
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY);
    if (stored === THEME_POLARITY.LIGHT || stored === THEME_POLARITY.DARK) {
      return stored;
    }
  } catch {
    // 在受限浏览器环境下忽略存储读取异常。
  }

  return THEME_POLARITY.LIGHT;
}

const activeTheme = ref<ThemePolarity>(detectInitialTheme());

/** 将主题极性写入根节点属性并持久化到 localStorage。 */
function applyTheme(theme: ThemePolarity): void {
  document.documentElement.setAttribute('data-theme', theme);
  try {
    window.localStorage.setItem(STORAGE_KEY, theme);
  } catch {
    // 忽略存储写入异常。
  }
}

// 挂载应用前即同步初始主题，避免首屏闪烁
applyTheme(activeTheme.value);

/**
 * 暴露响应式的主题极性状态及切换方法。
 */
export function useTheme() {
  const isDark = computed(() => activeTheme.value === THEME_POLARITY.DARK);

  function setTheme(theme: ThemePolarity): void {
    activeTheme.value = theme;
    applyTheme(theme);
  }

  function toggleTheme(): void {
    setTheme(isDark.value ? THEME_POLARITY.LIGHT : THEME_POLARITY.DARK);
  }

  return {
    theme: computed(() => activeTheme.value),
    isDark,
    setTheme,
    toggleTheme,
  };
}
