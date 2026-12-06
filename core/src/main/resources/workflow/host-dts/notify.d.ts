/** 通知发送选项 */
interface WorkflowNotifyOptions {
  /** 服务端预配置的通知渠道名称（与 url 二选一） */
  channel?: string;
  /** 直接指定 Webhook URL（受 SSRF 防护与域名策略约束） */
  url?: string;
  /** 通知标题 */
  title?: string;
  /** 通知正文 */
  text: string;
  /** 通知级别（默认 info） */
  level?: 'info' | 'warn' | 'error';
  /** 附带请求头（例如自定义鉴权 Token） */
  headers?: Record<string, string>;
  /** 附带结构化扩展数据 */
  extra?: Record<string, unknown>;
  /** 发送超时时间（毫秒） */
  timeoutMs?: number;
}

/** 通知发送结果 */
interface WorkflowNotifyResult {
  readonly ok: boolean;
  readonly status: number;
  readonly channel: string | null;
  readonly body: string;
}

/**
 * 工作流通知与 Webhook 推送能力。
 */
declare const notify: {
  /** 向配置渠道或指定 Webhook 发送结构化通知 */
  send(options: WorkflowNotifyOptions): WorkflowNotifyResult;
  /** 向指定 Webhook 直接推送自定义 JSON 载荷 */
  webhook(
    url: string,
    payload: Record<string, unknown>,
    options?: {
      headers?: Record<string, string>;
      timeoutMs?: number;
    },
  ): WorkflowNotifyResult;
  /** 查询服务端当前已配置的命名通知渠道列表 */
  channels(): string[];
};
