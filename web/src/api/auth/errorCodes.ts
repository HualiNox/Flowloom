/**
 * 认证与用户账户模块业务错误码定义，对应 Flowloom Core 的 AuthErrorCode 与 UserErrorCode。
 */

/** 认证相关业务错误码，对应 AuthErrorCode。 */
export const AUTH_ERROR_CODE = {
  UNAUTHORIZED: 'UNAUTHORIZED',
  INVALID_CREDENTIALS: 'INVALID_CREDENTIALS',
} as const;

export type AuthErrorCode =
  (typeof AUTH_ERROR_CODE)[keyof typeof AUTH_ERROR_CODE];

/** 用户凭据校验与重置业务错误码，对应 UserErrorCode。 */
export const USER_ERROR_CODE = {
  INVALID_USERNAME_LENGTH: 'INVALID_USERNAME_LENGTH',
  INVALID_USERNAME_CHARACTERS: 'INVALID_USERNAME_CHARACTERS',
  INVALID_PASSWORD_LENGTH: 'INVALID_PASSWORD_LENGTH',
  PASSWORDS_DO_NOT_MATCH: 'PASSWORDS_DO_NOT_MATCH',
  INVALID_OLD_PASSWORD: 'INVALID_OLD_PASSWORD',
  PASSWORD_UNCHANGED: 'PASSWORD_UNCHANGED',
} as const;

export type UserErrorCode =
  (typeof USER_ERROR_CODE)[keyof typeof USER_ERROR_CODE];
