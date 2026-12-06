/**
 * 全局管理员会话与实例引导状态管理。
 */

import {computed, ref} from 'vue';
import {
  getAdminAccount,
  getAdminAvatarUrl,
  login,
  logout,
} from '@/api/auth/authApi';
import {AUTH_ERROR_CODE} from '@/api/auth/errorCodes';
import type {AdminAccountResponse, LoginRequest} from '@/api/auth/types';
import {getBootstrapStatus} from '@/api/bootstrap/bootstrapApi';
import {
  BOOTSTRAP_PHASE,
  type BootstrapStatusResponse,
} from '@/api/bootstrap/types';
import {ApiRequestError} from '@/api/common/httpClient';
import {clearAgentsCache} from '@/composables/useAgentsCache';

export type LoginNotice = 'accountReset';

const bootstrapStatus = ref<BootstrapStatusResponse | null>(null);
const adminAccount = ref<AdminAccountResponse | null>(null);
const sessionChecked = ref<boolean>(false);
const checkingSession = ref<boolean>(false);
const loginNotice = ref<LoginNotice | null>(null);

/** 合并路由守卫触发的并发初始会话探测请求。 */
let pendingProbe: Promise<boolean> | null = null;
/** 合并布局与页面同时发起的并发账号读取请求。 */
let pendingAccountLoad: Promise<AdminAccountResponse | null> | null = null;

/**
 * 管理 Flowloom Core 的管理员登录会话及内存引导状态快照。
 */
export function useAuthSession() {
  const isAuthenticated = computed(() => bootstrapStatus.value !== null);
  const isInitialized = computed(
    () => bootstrapStatus.value?.phase === BOOTSTRAP_PHASE.INITIALIZED,
  );
  const isUpgrading = computed(
    () => bootstrapStatus.value?.phase === BOOTSTRAP_PHASE.UPGRADING,
  );

  const adminUsername = computed<string | null>(
    () => adminAccount.value?.username ?? null,
  );
  const hasAdminAvatar = computed<boolean>(
    () => adminAccount.value?.hasAvatar ?? false,
  );
  const adminAvatarUrl = computed<string | null>(() => {
    const account = adminAccount.value;
    if (!account?.hasAvatar) {
      return null;
    }
    return getAdminAvatarUrl(account.avatarVersion);
  });

  /**
   * 探测 `/api/v1/bootstrap/status` 以验证当前 Cookie 会话是否有效。
   * 返回 true 表示已登录。
   */
  async function ensureSessionChecked(): Promise<boolean> {
    if (sessionChecked.value) {
      return isAuthenticated.value;
    }

    if (pendingProbe) {
      return pendingProbe;
    }

    checkingSession.value = true;
    pendingProbe = (async () => {
      try {
        bootstrapStatus.value = await getBootstrapStatus();
        return true;
      } catch (error) {
        if (
          error instanceof ApiRequestError &&
          (error.status === 401 || error.code === AUTH_ERROR_CODE.UNAUTHORIZED)
        ) {
          bootstrapStatus.value = null;
          return false;
        }
        // 首次探测若后端暂不可达，视为未登录以便落入登录页，避免阻塞渲染。
        bootstrapStatus.value = null;
        return false;
      } finally {
        sessionChecked.value = true;
        checkingSession.value = false;
        pendingProbe = null;
      }
    })();

    return pendingProbe;
  }

  /**
   * 刷新当前已登录会话的实例引导状态快照。
   */
  async function refreshStatus(): Promise<BootstrapStatusResponse> {
    const status = await getBootstrapStatus();
    applyBootstrapStatus(status);
    return status;
  }

  /**
   * 读取并缓存当前已登录管理员账户信息（用户名与头像状态）；支持合并并发请求。
   */
  async function loadAdminAccount(
    force = false,
  ): Promise<AdminAccountResponse | null> {
    if (!force && adminAccount.value) {
      return adminAccount.value;
    }

    if (pendingAccountLoad) {
      return pendingAccountLoad;
    }

    pendingAccountLoad = (async () => {
      const account = await getAdminAccount();
      adminAccount.value = account;
      return account;
    })().finally(() => {
      pendingAccountLoad = null;
    });

    return pendingAccountLoad;
  }

  /**
   * 使用最新引导状态快照同步全局会话状态（例如保存引导草稿返回新快照后）。
   */
  function applyBootstrapStatus(status: BootstrapStatusResponse): void {
    bootstrapStatus.value = status;
    sessionChecked.value = true;
  }

  /** 更新内存缓存中的当前管理员账户信息（用户名与头像版本）。 */
  function applyAdminAccount(account: AdminAccountResponse | null): void {
    adminAccount.value = account;
  }

  /**
   * 使用管理员凭据登录，并在成功后获取实例引导阶段。
   */
  async function signIn(
    credentials: LoginRequest,
  ): Promise<BootstrapStatusResponse> {
    await login(credentials);
    loginNotice.value = null;
    adminAccount.value = null;
    return refreshStatus();
  }

  /**
   * 调用登出接口清除服务端会话 Cookie，并重置本地会话状态。
   */
  async function signOut(): Promise<void> {
    try {
      await logout();
    } finally {
      clearLocalSession();
    }
  }

  /** 仅重置客户端本地会话状态，不发起网络请求（例如收到 401 时）。 */
  function clearLocalSession(): void {
    bootstrapStatus.value = null;
    adminAccount.value = null;
    sessionChecked.value = true;
    clearAgentsCache();
  }

  /** 设置或清除登录页一次性提示标识（例如重置账号后跳转登录页）。 */
  function setLoginNotice(notice: LoginNotice | null): void {
    loginNotice.value = notice;
  }

  return {
    bootstrapStatus: computed(() => bootstrapStatus.value),
    adminAccount: computed(() => adminAccount.value),
    adminUsername,
    hasAdminAvatar,
    adminAvatarUrl,
    isAuthenticated,
    isInitialized,
    isUpgrading,
    sessionChecked: computed(() => sessionChecked.value),
    checkingSession: computed(() => checkingSession.value),
    loginNotice: computed(() => loginNotice.value),
    ensureSessionChecked,
    refreshStatus,
    loadAdminAccount,
    applyBootstrapStatus,
    applyAdminAccount,
    signIn,
    signOut,
    clearLocalSession,
    setLoginNotice,
  };
}
