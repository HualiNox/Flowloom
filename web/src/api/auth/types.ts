/**
 * 认证模块接口请求与响应类型契约，对应 Flowloom Core 的 auth 模块。
 */

/** POST /api/v1/auth/login 登录请求体，对应 LoginRequest。 */
export interface LoginRequest {
  readonly username: string;
  readonly password: string;
}

/** GET /api/v1/auth/account 管理员账户信息响应体，对应 AdminAccountResponse。 */
export interface AdminAccountResponse {
  readonly username: string;
  readonly hasAvatar: boolean;
  readonly avatarVersion: string | null;
}

/** POST /api/v1/auth/account/reset 管理员账号重置请求体，对应 ResetAdminAccountRequest。 */
export interface ResetAdminAccountRequest {
  readonly username: string;
  readonly oldPassword: string;
  readonly newPassword: string;
  readonly confirmPassword: string;
}
