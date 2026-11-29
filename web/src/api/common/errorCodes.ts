/**
 * 通用接口与客户端传输层错误码定义，对应 Flowloom Core 的 common/http 模块。
 */

/** 通用业务状态码。 */
export const COMMON_ERROR_CODE = {
  OK: 'OK',
} as const;

export type CommonErrorCode =
  (typeof COMMON_ERROR_CODE)[keyof typeof COMMON_ERROR_CODE];

/** 前端 HTTP 客户端与响应解包阶段生成的传输层错误码。 */
export const CLIENT_ERROR_CODE = {
  NETWORK_ERROR: 'NETWORK_ERROR',
  INVALID_RESPONSE: 'INVALID_RESPONSE',
} as const;

export type ClientErrorCode =
  (typeof CLIENT_ERROR_CODE)[keyof typeof CLIENT_ERROR_CODE];
