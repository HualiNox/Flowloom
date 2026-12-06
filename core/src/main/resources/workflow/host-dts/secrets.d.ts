/**
 * 工作流加密密钥库只读访问接口（密钥值由管理员在控制台配置并通过 AES-256-GCM 加密存储）。
 */
declare const secrets: {
  /** 按名称读取密钥值；不存在时返回 null */
  get(name: string): string | null;
  /** 按名称读取密钥值；不存在时抛出错误 */
  require(name: string): string;
  /** 判断指定密钥是否已配置 */
  has(name: string): boolean;
  /** 列出当前可用的所有密钥名称（不含明文值） */
  names(): string[];
};
