/**
 * Flowloom Web 简体中文文案资源表。
 */

export const ZH_CN_MESSAGES = {
  brand: {
    tagline: '个人多设备可编程管理平台',
  },
  controls: {
    switchToDark: '切换至深色模式',
    switchToLight: '切换至浅色模式',
    switchLanguage: 'Switch to English',
  },
  login: {
    title: '登录控制台',
    subtitle: '使用管理员凭据连接当前 Flowloom Core 实例',
    usernameLabel: '管理员用户名',
    usernamePlaceholder: '输入管理员用户名',
    passwordLabel: '密码',
    passwordPlaceholder: '输入管理员密码',
    showPassword: '显示密码',
    hidePassword: '隐藏密码',
    submit: '登录',
    submitting: '正在验证凭据...',
    usernameRequired: '请输入管理员用户名。',
    passwordRequired: '请输入密码。',
    invalidCredentials: '用户名或密码错误。',
    networkError: '无法连接 Flowloom Core 服务，请确认后端已启动。',
    unknownError: '登录失败，请稍后重试。',
  },
  setupHint: {
    trigger: '首次启动如何获取初始密码？',
    summary:
      '首次运行 Flowloom Core 时，系统会自动生成管理员账户，并将一次性初始密码写入宿主机的安全文件：',
    usernameLabel: '默认用户名：',
    passwordPathLabel: '初始密码路径：',
    passwordPathValue: 'secrets/initialAdminPassword',
    note: '完成初始化向导后，系统将清除该初始密码文件并使用您重置的新凭据。',
  },
  session: {
    authenticatedBadge: '会话已建立',
    authenticatedTitle: '已完成身份验证',
    authenticatedSubtitle:
      '当前已成功连接 Flowloom Core 并持有有效会话，后续页面接入后可在此继续导航。',
    instanceIdLabel: '实例 ID',
    phaseLabel: '引导阶段',
    refresh: '刷新状态',
    logout: '退出登录',
    loggingOut: '正在退出...',
  },
} as const;

export type LocaleMessages = typeof ZH_CN_MESSAGES;
