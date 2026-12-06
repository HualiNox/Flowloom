/** HTTP 请求方法 */
type FetchMethod =
  | 'GET'
  | 'POST'
  | 'PUT'
  | 'PATCH'
  | 'DELETE'
  | 'HEAD'
  | 'OPTIONS'
  | (string & {});

/** 请求头集合初始化参数 */
type HeadersInit =
  | Headers
  | Record<string, string>
  | ReadonlyArray<readonly [string, string]>;

/** HTTP 请求体允许的类型 */
type BodyInit = string | URLSearchParams | ArrayBuffer | ArrayBufferView;

/** 重定向处理策略 */
type RequestRedirect = 'follow' | 'manual' | 'error';

/**
 * 标准 Web Fetch 请求头集合（键名大小写不敏感）。
 */
declare class Headers {
  constructor(init?: HeadersInit);
  append(name: string, value: string): void;
  delete(name: string): void;
  get(name: string): string | null;
  has(name: string): boolean;
  set(name: string, value: string): void;
  forEach(
    callbackfn: (value: string, key: string, parent: Headers) => void,
    thisArg?: any,
  ): void;
  entries(): IterableIterator<[string, string]>;
  keys(): IterableIterator<string>;
  values(): IterableIterator<string>;
  [Symbol.iterator](): IterableIterator<[string, string]>;
}

/**
 * 标准 URL 查询参数构造与解析工具（自动按 `application/x-www-form-urlencoded` 编码）。
 */
declare class URLSearchParams {
  constructor(
    init?:
      | string
      | URLSearchParams
      | Record<string, string>
      | ReadonlyArray<readonly [string, string]>,
  );
  readonly size: number;
  append(name: string, value: string): void;
  delete(name: string, value?: string): void;
  get(name: string): string | null;
  getAll(name: string): string[];
  has(name: string, value?: string): boolean;
  set(name: string, value: string): void;
  sort(): void;
  toString(): string;
  forEach(
    callbackfn: (value: string, key: string, parent: URLSearchParams) => void,
    thisArg?: any,
  ): void;
  entries(): IterableIterator<[string, string]>;
  keys(): IterableIterator<string>;
  values(): IterableIterator<string>;
  [Symbol.iterator](): IterableIterator<[string, string]>;
}

/**
 * 用于取消或限时中止 `fetch()` 请求的中止信号对象。
 */
declare class AbortSignal {
  readonly aborted: boolean;
  readonly reason: unknown;
  throwIfAborted(): void;
  /** 创建一个已立即处于中止状态的 AbortSignal */
  static abort(reason?: unknown): AbortSignal;
  /** 创建一个在指定毫秒后自动触发超时的 AbortSignal */
  static timeout(milliseconds: number): AbortSignal;
}

/**
 * 标准请求中止控制器，用于按需取消进行中的 `fetch()` 请求。
 */
declare class AbortController {
  readonly signal: AbortSignal;
  abort(reason?: unknown): void;
}

/**
 * `fetch(input, init)` 请求配置选项（兼容 Web Fetch 标准并扩展 Agent 运维常用配置）。
 */
interface RequestInit {
  /** HTTP 方法（默认 `'GET'`） */
  method?: FetchMethod;
  /** 自定义请求头（支持对象、二维数组或 `Headers` 实例） */
  headers?: HeadersInit;
  /** 请求体（不支持用于 `GET` / `HEAD` 请求；发送 JSON 时请使用 `JSON.stringify(...)` 并设置 `Content-Type: application/json`） */
  body?: BodyInit | null;
  /** 重定向策略：`'follow'`（自动跟随，最多 10 跳，默认）、`'manual'`（不跟随，直接返回 3xx）或 `'error'`（遇到重定向即失败） */
  redirect?: RequestRedirect;
  /** 可选 `AbortSignal` 中止/超时信号 */
  signal?: AbortSignal | null;
  /** Flowloom 扩展：单次 HTTP 请求超时（毫秒，默认 30000，且受当前工作流运行总超时预算约束） */
  timeoutMs?: number;
  /** Flowloom 扩展：是否跳过 HTTPS 证书校验（默认 false，仅建议用于内网自签名服务） */
  insecure?: boolean;
}

/**
 * 标准 HTTP 请求对象，可传入 `fetch(request)` 发起请求。
 */
declare class Request {
  constructor(input: string | Request, init?: RequestInit);
  readonly url: string;
  readonly method: string;
  readonly headers: Headers;
  readonly redirect: RequestRedirect;
  readonly signal: AbortSignal | null;
  readonly bodyUsed: boolean;
  text(): Promise<string>;
  json<T = any>(): Promise<T>;
  arrayBuffer(): Promise<ArrayBuffer>;
  bytes(): Promise<Uint8Array>;
}

/**
 * 标准 HTTP 响应对象（注意：`text()` / `json()` / `arrayBuffer()` / `bytes()` 只能消费一次响应体，再次读取前请先 `clone()`）。
 */
declare class Response {
  /** 状态码在 200~299 范围内时为 true */
  readonly ok: boolean;
  /** HTTP 响应状态码（如 200、404、500） */
  readonly status: number;
  /** HTTP 响应状态文本（如 `'OK'`、`'Not Found'`） */
  readonly statusText: string;
  /** 最终请求 URL（自动跟随重定向后为最终目标地址） */
  readonly url: string;
  /** 请求过程中是否发生过 HTTP 重定向 */
  readonly redirected: boolean;
  readonly type: 'basic' | 'default' | 'error';
  /** 响应头集合 */
  readonly headers: Headers;
  /** 响应体是否已被消费 */
  readonly bodyUsed: boolean;
  /** 将响应体解码为 UTF-8 字符串 */
  text(): Promise<string>;
  /** 将响应体解析为 JSON 对象 */
  json<T = any>(): Promise<T>;
  /** 以原始二进制 `ArrayBuffer` 返回响应体 */
  arrayBuffer(): Promise<ArrayBuffer>;
  /** 以原始二进制 `Uint8Array` 返回响应体 */
  bytes(): Promise<Uint8Array>;
  /** 克隆当前响应对象以便多次消费响应体 */
  clone(): Response;
}

/**
 * 在目标执行 Agent 上发起标准异步 HTTP/HTTPS 网络请求（支持 `async/await` 与 `Promise.all` 并发请求）。
 *
 * @example
 * ```ts
 * const res = await fetch('https://api.example.com/hook', {
 *   method: 'POST',
 *   headers: { 'Content-Type': 'application/json' },
 *   body: JSON.stringify({ runId: ctx.runId }),
 *   timeoutMs: 5000,
 * });
 * if (!res.ok) throw new Error(`HTTP ${res.status}`);
 * return await res.json();
 * ```
 */
declare function fetch(
  input: string | Request,
  init?: RequestInit,
): Promise<Response>;
