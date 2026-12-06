/**
 * 认证与管理员账户接口，对应 Flowloom Core 的 auth 模块。
 */

import type {
  AdminAccountResponse,
  LoginRequest,
  ResetAdminAccountRequest,
} from '@/api/auth/types';
import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {
  apiRequest,
  ApiRequestError,
  resolveApiPath,
} from '@/api/common/httpClient';

/**
 * 使用管理员凭据登录并由服务端签发 HttpOnly 会话 Cookie。
 */
export async function login(payload: LoginRequest): Promise<void> {
  await apiRequest<null>('/api/v1/auth/login', {
    method: 'POST',
    body: payload,
  });
}

/**
 * 退出登录并清除服务端的当前会话与 Cookie。
 */
export async function logout(): Promise<void> {
  await apiRequest<null>('/api/v1/auth/logout', {
    method: 'POST',
  });
}

/**
 * 获取当前已登录管理员的基础账户信息（用户名与头像状态）。
 */
export async function getAdminAccount(
  signal?: AbortSignal,
): Promise<AdminAccountResponse> {
  const response = await apiRequest<AdminAccountResponse>(
    '/api/v1/auth/account',
    {
      method: 'GET',
      signal,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing admin account payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 上传并更新当前管理员头像，返回最新账户信息。
 */
export async function uploadAdminAvatar(
  file: Blob,
  fileName = 'avatar.png',
): Promise<AdminAccountResponse> {
  const formData = new FormData();
  formData.append('file', file, fileName);

  const response = await apiRequest<AdminAccountResponse>(
    '/api/v1/auth/account/avatar',
    {
      method: 'POST',
      body: formData,
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing admin account payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 移除当前管理员自定义头像，返回最新账户信息。
 */
export async function deleteAdminAvatar(): Promise<AdminAccountResponse> {
  const response = await apiRequest<AdminAccountResponse>(
    '/api/v1/auth/account/avatar',
    {
      method: 'DELETE',
    },
  );

  if (!response.data) {
    throw new ApiRequestError({
      message: 'Missing admin account payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data;
}

/**
 * 拼接带版本号的管理员头像访问地址，用于 `<img>` 展示与缓存刷新。
 */
export function getAdminAvatarUrl(
  avatarVersion?: string | null,
): string | null {
  if (!avatarVersion) {
    return null;
  }
  const encodedVersion = encodeURIComponent(avatarVersion);
  return resolveApiPath(`/api/v1/auth/account/avatar?v=${encodedVersion}`);
}

/**
 * 重置当前管理员用户名与密码。
 * 成功后服务端会撤销所有已有会话并清除当前 Cookie，调用方应清理本地会话并引导重新登录。
 */
export async function resetAdminAccount(
  payload: ResetAdminAccountRequest,
): Promise<void> {
  await apiRequest<null>('/api/v1/auth/account/reset', {
    method: 'POST',
    body: payload,
  });
}
