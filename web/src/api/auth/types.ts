/**
 * 认证模块接口请求与响应类型契约，对应 Flowloom Core 的 auth 模块。
 */

/** POST /api/v1/auth/login 登录请求体，对应 LoginRequest。 */
export interface LoginRequest {
  readonly username: string;
  readonly password: string;
}
