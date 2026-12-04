# Flowloom

Flowloom 是一个面向跨平台主机设备编排与运行态管理的轻量级控制系统，包含控制端服务、终端代理与命令行工具以及管理控制台。

## 文档目录

### Core (`docs/core/`)

- [架构与配置说明](./docs/core/架构与配置.md) —— 模块划分、请求过滤器链、统一响应体与配置属性参考
- [本地存储与信封加密](./docs/core/本地存储与信封加密.md) —— Home 目录结构、原子文件存储、KEK/DEK 双层信封加密与密钥轮换
- [引导初始化与实例管理](./docs/core/引导初始化与实例管理.md) —— 首次启动引导状态机、数据库三阶段预检、迁移与实例可达性校验
- [认证与会话管理](./docs/core/认证与会话管理.md) —— 初始管理员账号、Argon2id 密码哈希、HttpOnly 会话 Cookie 滑动续期
- [Agent 通信协议与管理接口](./docs/core/Agent通信协议与管理接口.md) —— X25519 + HKDF + AES-GCM 加密信道、Ed25519 请求签名、防重放与管理接口

### Agent (`docs/agent/`)

- [设备注册与安全通道](./docs/agent/设备注册.md) —— 一次性 Token 注册、S2C 密钥交换、确认握手与异常恢复策略
- [CLI 与守护进程](./docs/agent/CLI与守护进程.md) —— `flowloom` 命令集、`flowloomd` 心跳循环、跨平台本地 IPC、本地存储与系统快照采集

### Web (`docs/web/`)

- [架构与页面说明](./docs/web/架构与页面说明.md) —— 路由与会话守卫、引导向导、设备管理与快照展示、SWR 缓存及主题/国际化体系
