/**
 * 面向 Flowloom Core 会话认证的通用 HTTP 客户端。
 * 同时支持跨源场景（如 GitHub Pages）下的动态 Core 地址与 Bearer Token 认证，
 * 并保留同源/本地场景的 HttpOnly 会话 Cookie 兼容。
 */

import {CLIENT_ERROR_CODE} from '@/api/common/errorCodes';
import type {
  ApiRequestErrorOptions,
  ApiResponse,
  LocaleProvider,
  RequestOptions,
} from '@/api/common/types';

const SERVER_URL_STORAGE_KEY = 'flowloom.serverUrl';
const SERVER_URL_HISTORY_STORAGE_KEY = 'flowloom.serverUrlHistory';
const AUTH_TOKEN_STORAGE_KEY = 'flowloom.authToken';
const MAX_SERVER_URL_HISTORY = 5;

/** 可选的构建期默认后端基地址；留空时走同源或 Vite 开发代理（/api）。 */
const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(
  /\/+$/,
  '',
);

/** 开发环境下由 Vite 注入的默认后端代理地址（apiProxyTarget）。 */
const DEFAULT_API_BASE_URL = String(
  import.meta.env.VITE_DEFAULT_API_BASE_URL ?? '',
).replace(/\/+$/, '');

export interface ServerUrlValidationResult {
  readonly valid: boolean;
  readonly normalized: string;
  readonly reason?: 'protocol' | 'format';
}

export interface ServerPingResult {
  readonly instanceId: string;
  readonly latencyMs: number;
}

function readStorage(key: string): string | null {
  if (typeof window === 'undefined') {
    return null;
  }
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeStorage(key: string, value: string | null): void {
  if (typeof window === 'undefined') {
    return;
  }
  try {
    if (value === null || value === '') {
      window.localStorage.removeItem(key);
    } else {
      window.localStorage.setItem(key, value);
    }
  } catch {
    // 忽略浏览器隐私模式或存储受限异常
  }
}

/**
 * 校验并规范化用户输入的 Core 服务器地址。
 * 留空表示回退到构建期 `VITE_API_BASE_URL` 或同源地址。
 */
export function validateServerUrl(raw: string): ServerUrlValidationResult {
  const trimmed = raw.trim();
  if (!trimmed) {
    return {valid: true, normalized: ''};
  }

  const hasControlOrWhitespace = [...trimmed].some((char) => {
    const code = char.charCodeAt(0);
    return /\s/.test(char) || code < 32 || code === 127;
  });
  if (hasControlOrWhitespace || trimmed.includes('?') || trimmed.includes('#')) {
    return {valid: false, normalized: '', reason: 'format'};
  }

  if (!/^https?:\/\//i.test(trimmed)) {
    return {valid: false, normalized: '', reason: 'protocol'};
  }

  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      return {valid: false, normalized: '', reason: 'protocol'};
    }
    const cleanPath = parsed.pathname.replace(/\/+$/, '');
    const strippedApiPath = cleanPath.replace(
      /(\/api\/v1\/instance\/ping|\/api\/v1|\/api)$/i,
      '',
    );
    const normalized = `${parsed.origin}${strippedApiPath}`.replace(/\/+$/, '');
    return {valid: true, normalized};
  } catch {
    return {valid: false, normalized: '', reason: 'format'};
  }
}

/** 规范化 Core 服务器地址，无法解析时回退为去首尾空白与尾部斜杠后的字符串。 */
export function normalizeServerUrl(raw: string): string {
  const result = validateServerUrl(raw);
  if (result.valid) {
    return result.normalized;
  }
  return raw.trim().replace(/\/+$/, '');
}

/** 读取持久化保存的动态 Core 服务器地址；未设置时返回空串。 */
export function getStoredServerUrl(): string {
  const raw = readStorage(SERVER_URL_STORAGE_KEY);
  if (!raw) {
    return '';
  }
  const result = validateServerUrl(raw);
  return result.valid ? result.normalized : '';
}

/** 持久化动态 Core 服务器地址（传空串则清除），返回规范化后的地址。 */
export function setStoredServerUrl(rawUrl: string): string {
  const result = validateServerUrl(rawUrl);
  const normalized = result.valid ? result.normalized : '';
  writeStorage(SERVER_URL_STORAGE_KEY, normalized || null);
  return normalized;
}

/** 读取浏览器保存的历史 API 地址列表（按最近使用倒序）。 */
export function getServerUrlHistory(): string[] {
  const raw = readStorage(SERVER_URL_HISTORY_STORAGE_KEY);
  if (!raw) {
    return [];
  }
  try {
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      return [];
    }
    const deduped: string[] = [];
    for (const item of parsed) {
      if (typeof item !== 'string') {
        continue;
      }
      const validation = validateServerUrl(item);
      if (
        validation.valid &&
        validation.normalized &&
        !deduped.includes(validation.normalized)
      ) {
        deduped.push(validation.normalized);
      }
      if (deduped.length >= MAX_SERVER_URL_HISTORY) {
        break;
      }
    }
    return deduped;
  } catch {
    return [];
  }
}

/** 将有效的 API 地址记入浏览器历史列表，便于后续快速选用。 */
export function recordServerUrlHistory(rawUrl: string): string[] {
  const validation = validateServerUrl(rawUrl);
  if (!validation.valid || !validation.normalized) {
    return getServerUrlHistory();
  }
  const current = getServerUrlHistory().filter(
    (item) => item !== validation.normalized,
  );
  const next = [validation.normalized, ...current].slice(
    0,
    MAX_SERVER_URL_HISTORY,
  );
  writeStorage(SERVER_URL_HISTORY_STORAGE_KEY, JSON.stringify(next));
  return next;
}

/** 判断在当前 HTTPS 页面下，目标 HTTP 地址是否会触发浏览器混合内容拦截。 */
export function isMixedContentServerUrl(rawUrl: string): boolean {
  if (typeof window === 'undefined' || window.location.protocol !== 'https:') {
    return false;
  }
  const validation = validateServerUrl(rawUrl);
  if (!validation.valid || !validation.normalized) {
    return false;
  }
  try {
    const parsed = new URL(validation.normalized);
    if (parsed.protocol !== 'http:') {
      return false;
    }
    const host = parsed.hostname.toLowerCase();
    return (
      host !== 'localhost' &&
      host !== '127.0.0.1' &&
      host !== '[::1]' &&
      host !== '::1'
    );
  } catch {
    return false;
  }
}

/** 读取当前保存的管理员 Bearer 会话令牌。 */
export function getAuthToken(): string | null {
  const token = readStorage(AUTH_TOKEN_STORAGE_KEY);
  return token && token.trim() ? token.trim() : null;
}

/** 保存或清除管理员 Bearer 会话令牌。 */
export function setAuthToken(token: string | null): void {
  const normalized = token?.trim() ?? '';
  writeStorage(AUTH_TOKEN_STORAGE_KEY, normalized || null);
}

/** 获取默认填充的本地 API 地址（优先构建配置或代理目标，回退 http://localhost:8080）。 */
export function getDefaultServerUrl(): string {
  return API_BASE_URL || DEFAULT_API_BASE_URL || 'http://localhost:8080';
}

/** 获取当前生效的运行时后端基地址（优先用户配置，其次 VITE_API_BASE_URL）。 */
export function getEffectiveApiBase(): string {
  return getStoredServerUrl() || API_BASE_URL;
}

/**
 * 拼接面向当前前端配置的可访问接口路径（用于 fetch / WebSocket 等请求）。
 */
export function resolveApiPath(path: string, overrideBase?: string): string {
  const base =
    overrideBase !== undefined
      ? normalizeServerUrl(overrideBase)
      : getEffectiveApiBase();
  return `${base}${path}`;
}

/**
 * 获取当前前端使用的 API 基础 URL。
 * 优先返回用户配置的 Core 服务器地址或 `VITE_API_BASE_URL`；其次使用 Vite 注入的 `apiProxyTarget`；
 * 未配置时回退至当前页面 `window.location.origin`。
 */
export function getApiBaseUrl(): string {
  const configured =
    getStoredServerUrl() || API_BASE_URL || DEFAULT_API_BASE_URL;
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

/** 构造携带语言头与 Bearer 会话令牌的请求头映射。 */
export function buildAuthHeaders(
  extraHeaders?: Record<string, string>,
): Record<string, string> {
  const headers: Record<string, string> = {
    'Accept-Language': activeLocaleProvider(),
    ...extraHeaders,
  };
  const token = getAuthToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  return headers;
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
 * 探测指定或当前 Core 服务器的连通性与 CORS 可访问性（`GET /api/v1/instance/ping`）。
 */
export async function pingServer(
  targetServerUrl?: string,
  signal?: AbortSignal,
): Promise<ServerPingResult> {
  const url = resolveApiPath('/api/v1/instance/ping', targetServerUrl);
  const startedAt =
    typeof performance !== 'undefined' ? performance.now() : Date.now();

  let response: Response;
  try {
    response = await fetch(url, {
      method: 'GET',
      credentials: 'include',
      cache: 'no-store',
      headers: {
        Accept: 'application/json',
        'Accept-Language': activeLocaleProvider(),
      },
      signal,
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

  const endedAt =
    typeof performance !== 'undefined' ? performance.now() : Date.now();
  const payload =
    await parseJsonSafely<ApiResponse<{instanceId?: string}>>(response);

  if (!response.ok) {
    throw new ApiRequestError({
      message: payload?.message || `HTTP ${response.status}`,
      status: response.status,
      code: payload?.code || `HTTP_${response.status}`,
      data: payload?.data,
    });
  }

  const instanceId = payload?.data?.instanceId;
  if (!instanceId) {
    throw new ApiRequestError({
      message: 'Unexpected response from server',
      status: response.status,
      code: CLIENT_ERROR_CODE.INVALID_RESPONSE,
    });
  }

  return {
    instanceId,
    latencyMs: Math.max(1, Math.round(endedAt - startedAt)),
  };
}

/**
 * 向 Flowloom Core 发起 HTTP 请求并解包标准 `ApiResponse<T>`。
 * 自动携带 `Authorization: Bearer <token>`（若已登录）与 `credentials: 'include'`。
 */
export async function apiRequest<T>(
  path: string,
  options: RequestOptions = {},
): Promise<ApiResponse<T>> {
  const url = resolveApiPath(path);
  const headers = buildAuthHeaders({
    Accept: 'application/json',
  });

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
