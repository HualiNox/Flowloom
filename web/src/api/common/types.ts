/**
 * 通用 HTTP 通信与 API 响应契约，对应 Flowloom Core 的 common/http 定义。
 */

/** Core 接口统一返回的标准 JSON 响应体。 */
export interface ApiResponse<T = unknown> {
  readonly code: string;
  readonly message?: string;
  readonly data?: T;
}

/** 返回当前 Accept-Language 请求头值的回调类型。 */
export type LocaleProvider = () => string;

/** 单次 HTTP 请求配置。 */
export interface RequestOptions {
  readonly method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  readonly body?: unknown;
  readonly signal?: AbortSignal;
}

/** 构造 ApiRequestError 时使用的结构化参数。 */
export interface ApiRequestErrorOptions {
  readonly message: string;
  readonly status: number;
  readonly code: string;
  readonly data?: unknown;
  readonly isNetworkError?: boolean;
}
