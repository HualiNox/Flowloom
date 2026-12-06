/** HTTP 请求配置选项 */
interface WorkflowHttpRequestOptions {
  /** 请求方法（仅 http.request 需要指定，默认 GET） */
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE' | 'HEAD';
  /** 请求 URL（http.request 时必填） */
  url?: string;
  /** 附加查询参数 */
  query?: Record<string, string | number | boolean | null | undefined>;
  /** 请求头 */
  headers?: Record<string, string>;
  /** 请求体（字符串直接发送；对象/数组自动按 JSON 序列化并附带 Content-Type） */
  body?: unknown;
  /** 单次请求超时时间（毫秒，受服务端上限约束） */
  timeoutMs?: number;
  /** 是否跟随 3xx 重定向（默认 true，每跳均受 SSRF 校验保护） */
  followRedirects?: boolean;
}

/** HTTP 响应对象 */
interface WorkflowHttpResponse<TJson = unknown> {
  /** 状态码在 200..299 之间时为 true */
  readonly ok: boolean;
  readonly status: number;
  readonly url: string;
  readonly headers: Readonly<Record<string, string>>;
  /** 响应纯文本内容（受服务端体积上限约束） */
  readonly text: string;
  /** 若响应可解析为 JSON 则返回解析后的值，否则为 null */
  readonly json: TJson | null;
  readonly durationMs: number;
}

/**
 * 受 SSRF 防护、超时与体积上限约束的 HTTP 客户端。
 */
declare const http: {
  request<TJson = unknown>(
    options: WorkflowHttpRequestOptions & { url: string },
  ): WorkflowHttpResponse<TJson>;
  get<TJson = unknown>(
    url: string,
    options?: Omit<WorkflowHttpRequestOptions, 'method' | 'url' | 'body'>,
  ): WorkflowHttpResponse<TJson>;
  post<TJson = unknown>(
    url: string,
    body?: unknown,
    options?: Omit<WorkflowHttpRequestOptions, 'method' | 'url' | 'body'>,
  ): WorkflowHttpResponse<TJson>;
  put<TJson = unknown>(
    url: string,
    body?: unknown,
    options?: Omit<WorkflowHttpRequestOptions, 'method' | 'url' | 'body'>,
  ): WorkflowHttpResponse<TJson>;
  patch<TJson = unknown>(
    url: string,
    body?: unknown,
    options?: Omit<WorkflowHttpRequestOptions, 'method' | 'url' | 'body'>,
  ): WorkflowHttpResponse<TJson>;
  delete<TJson = unknown>(
    url: string,
    options?: Omit<WorkflowHttpRequestOptions, 'method' | 'url'>,
  ): WorkflowHttpResponse<TJson>;
};
