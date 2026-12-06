/**
 * 面向 Flowloom Core 会话 Cookie 认证的通用 HTTP 客户端。
 */

import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import type {
  ApiRequestErrorOptions,
  ApiResponse,
  LocaleProvider,
  RequestOptions,
} from '@/api/common/types';

/** 可选的后端基地址；留空时走同源或 Vite 开发代理（/api）。 */
const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(
  /\/+$/,
  '',
);

/** 开发环境下由 Vite 注入的默认后端代理地址（apiProxyTarget）。 */
const DEFAULT_API_BASE_URL = String(
  import.meta.env.VITE_DEFAULT_API_BASE_URL ?? '',
).replace(/\/+$/, '');

/**
 * 拼接面向当前前端配置的可访问接口路径（用于 `<img>` 等原生资源请求）。
 */
export function resolveApiPath(path: string): string {
  return `${API_BASE_URL}${path}`;
}

/**
 * 获取当前前端使用的 API 基础 URL。
 * 优先返回显式配置的 `VITE_API_BASE_URL`；其次使用 Vite 注入的 `apiProxyTarget`；
 * 未配置时回退至当前页面 `window.location.origin`。
 */
export function getApiBaseUrl(): string {
  const configured = API_BASE_URL || DEFAULT_API_BASE_URL;
  if (configured) {
    if (/^https?:\/\//i.test(configured)) {
      return configured;
    }
    if (typeof window !== 'undefined' && configured.startsWith('/')) {
      return `${window.location.origin}${configured}`;
    }
    return configured;
  }
  return typeof window !== 'undefined' ? window.location.origin : '';
}

let activeLocaleProvider: LocaleProvider = () => 'zh-CN';

/** 注册语言提供器，用于随请求自动携带 Accept-Language 头对接后端国际化。 */
export function setLocaleProvider(provider: LocaleProvider): void {
  activeLocaleProvider = provider;
}

/** 当 Core 接口请求失败、网络不可达或返回非 2xx 状态码时抛出的结构化异常。 */
export class ApiRequestError extends Error {
  /** HTTP 状态码；网络异常时为 0。 */
  readonly status: number;
  /** Core 返回的业务错误码或客户端生成的传输层错误码。 */
  readonly code: string;
  /** 错误响应附带的业务载荷（如确认失败时的 failedStep）。 */
  readonly data?: unknown;
  /** 是否为断网/后端未启动等传输层异常。 */
  readonly isNetworkError: boolean;

  constructor(options: ApiRequestErrorOptions) {
    super(options.message);
    this.name = 'ApiRequestError';
    this.status = options.status;
    this.code = options.code;
    this.data = options.data;
    this.isNetworkError = options.isNetworkError ?? false;
  }
}

/**
 * 向 Flowloom Core 发起 HTTP 请求并解包标准 `ApiResponse<T>`。
 * 默认携带 `credentials: 'include'` 以透传 HttpOnly 会话 Cookie。
 */
export async function apiRequest<T>(
  path: string,
  options: RequestOptions = {},
): Promise<ApiResponse<T>> {
  const url = resolveApiPath(path);
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'Accept-Language': activeLocaleProvider(),
  };

  let requestBody: BodyInit | undefined;
  if (options.body instanceof FormData) {
    // 浏览器会自动为 FormData 生成包含 boundary 的 multipart Content-Type
    requestBody = options.body;
  } else if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    requestBody = JSON.stringify(options.body);
  }

  let response: Response;
  try {
    response = await fetch(url, {
      method: options.method ?? 'GET',
      credentials: 'include',
      headers,
      body: requestBody,
      signal: options.signal,
    });
  } catch (error) {
    const message =
      error instanceof Error ? error.message : 'Network request failed';
    throw new ApiRequestError({
      message,
      status: 0,
      code: CLIENT_ERROR_CODE.NETWORK_ERROR,
      isNetworkError: true,
    });
  }

  const payload = await parseJsonSafely<ApiResponse<T>>(response);

  if (!response.ok) {
    throw new ApiRequestError({
      message: payload?.message || `HTTP ${response.status}`,
      status: response.status,
      code: payload?.code || `HTTP_${response.status}`,
      data: payload?.data,
    });
  }

  if (!payload) {
    throw new ApiRequestError({
      message: 'Empty response from server',
      status: response.status,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return payload;
}

/** 仅在响应头声明为 JSON 时解析响应体，避免非 JSON 错误页触发二次异常。 */
async function parseJsonSafely<T>(response: Response): Promise<T | null> {
  const contentType = response.headers.get('content-type') ?? '';
  if (!contentType.includes('application/json')) {
    return null;
  }

  try {
    return (await response.json()) as T;
  } catch {
    return null;
  }
}
