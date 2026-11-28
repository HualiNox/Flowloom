/**
 * 认证业务接口与契约，对应 Flowloom Core 的 auth 模块。
 */

import {apiRequest} from '@/api/common/httpClient';

/** 认证相关业务错误码，对应 AuthErrorCode。 */
export const AUTH_ERROR_CODE = {
  UNAUTHORIZED: 'UNAUTHORIZED',
  INVALID_CREDENTIALS: 'INVALID_CREDENTIALS',
} as const;

export type AuthErrorCode =
  (typeof AUTH_ERROR_CODE)[keyof typeof AUTH_ERROR_CODE];

/** POST /api/v1/auth/login 登录请求体，对应 LoginRequest。 */
export interface LoginRequest {
  readonly username: string;
  readonly password: string;
}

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
