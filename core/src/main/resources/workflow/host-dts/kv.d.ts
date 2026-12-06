/**
 * 按当前工作流隔离的持久化键值存储（跨重启保留，适合游标、去重与告警节流）。
 */
declare const kv: {
  /** 读取键值；不存在或已过期时返回 null */
  get<T = unknown>(key: string): T | null;
  /** 写入 JSON 兼容值；可选传入 ttlMs（毫秒）设置过期时间 */
  set(key: string, value: unknown, ttlMs?: number): void;
  /** 删除指定键；键原本存在返回 true */
  delete(key: string): boolean;
  /** 判断键是否存在且未过期 */
  has(key: string): boolean;
  /** 列出当前工作流下的所有有效键（可按前缀过滤） */
  keys(prefix?: string): string[];
  /** 原子递增数值计数器并返回递增后的新值（delta 默认为 1） */
  increment(key: string, delta?: number): number;
};
