/**
 * 认证与管理员账户接口，对应 Flowloom Core 的 auth 模块。
 */

import type {
  AdminAccountResponse,
  LoginRequest,
  LoginResponse,
  ResetAdminAccountRequest,
  WsTicketResponse,
} from '@/api/auth/types';
import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import {
  apiRequest,
  ApiRequestError,
  buildAuthHeaders,
  resolveApiPath,
  setAuthToken,
} from '@/api/common/httpClient';

/**
 * 使用管理员凭据登录：服务端签发 HttpOnly 会话 Cookie 并在响应体返回 Bearer Token（供跨域部署使用）。
 */
export async function login(payload: LoginRequest): Promise<void> {
  const response = await apiRequest<LoginResponse | null>(
    '/api/v1/auth/login',
    {
      method: 'POST',
      body: payload,
    },
  );
  if (response.data?.token) {
    setAuthToken(response.data.token);
  }
}

/**
 * 退出登录并清除服务端的当前会话与客户端本地会话令牌。
 */
export async function logout(): Promise<void> {
  try {
    await apiRequest<null>('/api/v1/auth/logout', {
      method: 'POST',
    });
  } finally {
    setAuthToken(null);
  }
}

/**
 * 申请用于管理员终端 WebSocket 握手的一次性短期票据（30 秒内单次有效）。
 */
export async function createWsTicket(signal?: AbortSignal): Promise<string> {
  const response = await apiRequest<WsTicketResponse>(
    '/api/v1/auth/ws-ticket',
    {
      method: 'POST',
      signal,
    },
  );

  if (!response.data?.ticket) {
    throw new ApiRequestError({
      message: 'Missing WebSocket ticket payload',
      status: 200,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return response.data.ticket;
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
 * 通过 fetch + Bearer 认证拉取管理员头像二进制并转为本地 Blob URL，
 * 避免跨域场景下原生 `<img>` 标签无法携带 `Authorization` 请求头的问题。
 */
export async function fetchAdminAvatarBlobUrl(
  avatarVersion?: string | null,
  signal?: AbortSignal,
): Promise<string | null> {
  if (!avatarVersion) {
    return null;
  }
  const encodedVersion = encodeURIComponent(avatarVersion);
  const url = resolveApiPath(`/api/v1/auth/account/avatar?v=${encodedVersion}`);
  const response = await fetch(url, {
    method: 'GET',
    credentials: 'include',
    headers: buildAuthHeaders(),
    signal,
  });

  if (!response.ok) {
    return null;
  }

  const blob = await response.blob();
  if (blob.size === 0) {
    return null;
  }

  return URL.createObjectURL(blob);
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
