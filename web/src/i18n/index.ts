/**
 * 基于 vue-i18n 的应用国际化配置。
 * 自动同步当前语言到 `<html lang>`、localStorage 以及 HTTP 请求头 `Accept-Language`。
 */

import {createI18n} from 'vue-i18n';
import {setLocaleProvider} from '@/api/common/httpClient';
import {EN_US_MESSAGES} from '@/i18n/locales/en-US';
import {ZH_CN_MESSAGES, type LocaleMessages} from '@/i18n/locales/zh-CN';

/** 应用支持的语言代码常量（同时用作 Accept-Language 值）。 */
export const SUPPORTED_LOCALES = {
  ZH_CN: 'zh-CN',
  EN_US: 'en-US',
} as const;

export type SupportedLocale =
  (typeof SUPPORTED_LOCALES)[keyof typeof SUPPORTED_LOCALES];

const STORAGE_KEY = 'flowloom.locale';

/**
 * 解析初始语言：优先读取用户本地持久化配置，其次按浏览器首选语言回退。
 */
function detectInitialLocale(): SupportedLocale {
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY);
    if (
      stored === SUPPORTED_LOCALES.ZH_CN ||
      stored === SUPPORTED_LOCALES.EN_US
    ) {
      return stored;
    }
  } catch {
    // 在受限浏览器环境下忽略存储读取异常。
  }

  const browserLang = window.navigator.language.toLowerCase();
  return browserLang.startsWith('zh')
    ? SUPPORTED_LOCALES.ZH_CN
    : SUPPORTED_LOCALES.EN_US;
}

const initialLocale = detectInitialLocale();

/** 全局 vue-i18n 实例（启用 Composition API 模式与强类型文案校验）。 */
export const i18n = createI18n<[LocaleMessages], SupportedLocale, false>({
  legacy: false,
  locale: initialLocale,
  fallbackLocale: SUPPORTED_LOCALES.EN_US,
  messages: {
    [SUPPORTED_LOCALES.ZH_CN]: ZH_CN_MESSAGES,
    [SUPPORTED_LOCALES.EN_US]: EN_US_MESSAGES as LocaleMessages,
  },
});

/** 同步更新文档语言属性与本地存储记录。 */
function syncSideEffects(locale: SupportedLocale): void {
  document.documentElement.lang = locale;
  try {
    window.localStorage.setItem(STORAGE_KEY, locale);
  } catch {
    // 忽略存储写入异常。
  }
}

// 初始化时即绑定 HTTP 请求语言提供器并同步 DOM 状态
setLocaleProvider(() => i18n.global.locale.value);
syncSideEffects(initialLocale);

/** 获取当前生效的应用语言标识。 */
export function getActiveLocale(): SupportedLocale {
  return i18n.global.locale.value;
}

/** 切换当前 vue-i18n 语言并持久化保存。 */
export function setAppLocale(locale: SupportedLocale): void {
  i18n.global.locale.value = locale;
  syncSideEffects(locale);
}

/** 在简体中文与英文之间切换。 */
export function toggleAppLocale(): void {
  const next =
    i18n.global.locale.value === SUPPORTED_LOCALES.ZH_CN
      ? SUPPORTED_LOCALES.EN_US
      : SUPPORTED_LOCALES.ZH_CN;
  setAppLocale(next);
}
