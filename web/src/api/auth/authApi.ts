/**
 * 认证业务接口，对应 Flowloom Core 的 auth 模块。
 */

import type {LoginRequest} from '@/api/auth/types';
import {apiRequest} from '@/api/common/httpClient';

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
