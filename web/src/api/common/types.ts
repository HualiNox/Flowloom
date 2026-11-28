/**
 * 通用 API 响应契约，对应 Flowloom Core 的 common/http 定义。
 */

/** 通用业务状态码。 */
export const COMMON_ERROR_CODE = {
  OK: 'OK',
} as const;

export type CommonErrorCode =
  (typeof COMMON_ERROR_CODE)[keyof typeof COMMON_ERROR_CODE];

/** Core 接口统一返回的标准 JSON 响应体。 */
export interface ApiResponse<T = unknown> {
  readonly code: string;
  readonly message?: string;
  readonly data?: T;
}
