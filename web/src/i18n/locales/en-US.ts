/**
 * Flowloom Web 英文文案资源表。
 */

import type {LocaleMessages} from '@/i18n/locales/zh-CN';

/** 递归放宽字面量字符串为 string，用于校验多语言结构一致性。 */
type DeepString<T> = {
  readonly [K in keyof T]: T[K] extends string ? string : DeepString<T[K]>;
};

export const EN_US_MESSAGES: DeepString<LocaleMessages> = {
  brand: {
    tagline: 'Personal Multi-Device Programmable Control Plane',
  },
  controls: {
    switchToDark: 'Switch to dark polarity',
    switchToLight: 'Switch to light polarity',
    switchLanguage: '切换至简体中文',
  },
  login: {
    title: 'Sign in',
    subtitle:
      'Authenticate with your administrator credentials for Flowloom Core',
    usernameLabel: 'Administrator Username',
    usernamePlaceholder: 'Enter administrator username',
    passwordLabel: 'Password',
    passwordPlaceholder: 'Enter administrator password',
    showPassword: 'Show password',
    hidePassword: 'Hide password',
    submit: 'Continue',
    submitting: 'Verifying credentials...',
    usernameRequired: 'Please enter the administrator username.',
    passwordRequired: 'Please enter your password.',
    invalidCredentials: 'Invalid username or password.',
    networkError:
      'Unable to reach Flowloom Core. Verify that the backend service is running.',
    unknownError: 'Sign-in failed. Please try again.',
  },
  setupHint: {
    trigger: 'First-time launch? Locate your initial password',
    summary:
      'On first startup, Flowloom Core creates the administrator account and writes a generated password to disk:',
    usernameLabel: 'Default username:',
    passwordPathLabel: 'Password file:',
    passwordPathValue: 'secrets/initialAdminPassword',
    note: 'Once initial setup is confirmed, this file is removed automatically.',
  },
  session: {
    authenticatedBadge: 'Session Active',
    authenticatedTitle: 'Authenticated',
    authenticatedSubtitle:
      'Connected to Flowloom Core with an active administrator session. Subsequent views can hook in here.',
    instanceIdLabel: 'Instance ID',
    phaseLabel: 'Bootstrap Phase',
    refresh: 'Refresh Status',
    logout: 'Sign out',
    loggingOut: 'Signing out...',
  },
} as const;
