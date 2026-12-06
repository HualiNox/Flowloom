# Flowloom

Flowloom（`v1.0.0`）是一个面向跨平台主机设备编排、远程终端与声明式流水线执行的轻量级控制系统，包含 **Core 控制端（Kotlin / Spring Boot）**、**Agent 终端代理与 CLI（Rust）** 以及 **Web 管理控制台（Vue 3 / TypeScript）**。

## 文档目录

### Core (`docs/core/`)

- [架构与配置说明](./docs/core/架构与配置.md) —— 模块划分、路由与过滤器链、统一响应体与配置属性参考
- [本地存储与信封加密](./docs/core/本地存储与信封加密.md) —— Home 目录结构、原子文件存储、KEK/DEK 双层信封加密与密钥轮换
- [引导初始化与实例管理](./docs/core/引导初始化与实例管理.md) —— 首次启动引导状态机、数据库三阶段预检、迁移与实例可达性校验
- [认证与会话管理](./docs/core/认证与会话管理.md) —— 初始管理员账号、Argon2id 密码哈希、HttpOnly 会话 Cookie 滑动续期与管理员头像
- [Agent 通信协议与管理接口](./docs/core/Agent通信协议与管理接口.md) —— 加密 WebSocket 主通道、HTTP 验签与加密兜底、远程终端中继、设备指纹与管理接口
- [工作流编排与环境变量](./docs/core/工作流编排与环境变量.md) —— 声明式工作流 DSL、虚拟线程调度、Agent 远端 DAG 执行、SSE 日志流与 `env` / `runtimeEnv` 环境变量体系

### Agent (`docs/agent/`)

- [设备注册与安全通道](./docs/agent/设备注册.md) —— 一次性 Token 注册、S2C 密钥交换、确认握手与异常恢复策略
- [CLI 与守护进程](./docs/agent/CLI与守护进程.md) —— `flowloom` 命令集、`flowloomd` WS 主通道、OS 鉴权远程终端、Boa JS 工作流与多线程 DAG 执行引擎

### Web (`docs/web/`)

- [架构与页面说明](./docs/web/架构与页面说明.md) —— 路由与会话守卫、引导向导、设备终端、Buildkite 风格流水线与 DAG 画布、Monaco TypeScript LSP 与变量管理
