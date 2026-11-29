/**
 * 认证模块业务错误码定义，对应 Flowloom Core 的 AuthErrorCode。
 */

/** 认证相关业务错误码，对应 AuthErrorCode。 */
export const AUTH_ERROR_CODE = {
  UNAUTHORIZED: 'UNAUTHORIZED',
  INVALID_CREDENTIALS: 'INVALID_CREDENTIALS',
} as const;

export type AuthErrorCode =
  (typeof AUTH_ERROR_CODE)[keyof typeof AUTH_ERROR_CODE];
