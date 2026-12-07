# 更新日志

## 未发布

### 实现了哪些（新增功能）

#### Agent 终端代理与 CLI（`flowloomd` / `flowloom`）

- **Agent CLI 自更新命令与 `dev` 更新通道（`flowloom update` / `upgrade`）**
  - 新增 `flowloom update` 子命令（别名 `upgrade`）及根命令 `--version` 支持；默认 `stable` 通道从 GitHub Releases 解析最新稳定版（优先请求 Releases API，异常时回退至 `releases/latest` 重定向解析），支持 `--check`、`--version <VERSION>`（升级与降级）、`--force` 与 `--no-restart`。
  - **新增 `dev` 更新通道（`--channel dev` / `FLOWLOOM_UPDATE_CHANNEL`）**：支持显式在 `stable` 与 `dev` 通道间双向切换；`dev` 通道从 GitHub `/releases` 选取最新 Pre-release（兼容滚动 `dev` tag 与语义化预发布 tag），并在 API 受限时回退直读 `dev/SHA256SUMS.txt`；`agent_core::AGENT_VERSION` 支持通过编译期 `FLOWLOOM_AGENT_VERSION` 注入精确构建号与短 SHA，并同步适配 Linux `.deb`/`.rpm`/`.pkg.tar.zst` 版本格式、RPM 升降级判定与 Windows MSI 同主版本切换卸载重装。
  - **下载前权限预检与强制校验**：在拉取产物前提前校验系统包提权状态（Linux `geteuid() == 0` / Windows `TokenElevation`）或目标目录写权限；下载后强制核对 `SHA256SUMS.txt` 校验和，拒绝校验缺失或不匹配的产物。
  - **系统包管理器协同更新**：自动识别 Linux `.deb`（`dpkg-query` → `apt-get` / `dpkg`）、`.rpm`（`rpm` → `dnf` / `yum` / `rpm`）、Arch `.pkg.tar.zst`（`pacman`）与 Windows `.msi`（安装路径与卸载注册表 → `msiexec.exe`，提前重命名移开运行中 `.exe` 规避文件锁），下载对应安装包交由系统包管理器完成升级、降级或重装；对 Homebrew、Scoop、WinGet 与 Docker 容器安装环境默认提示对应升级方式。
  - **通用压缩包原子替换**：针对 `.tar.gz` / `.zip` 手动部署提供同目录 `.tmp` 暂存与原子替换（失败自动回滚，Windows 采用 `.old.<pid>` 改名交换）。
- **`flowloomd` 热重启与 IPC 协议扩展**
  - 本地 IPC 协议（`agent_core`）新增 `IpcRequest::Restart` 与 `IpcResponse::Restarting { pid }`。
  - `flowloomd` 启动时捕获初始可执行文件路径（兼容去除 Linux 覆盖替换后 `/proc/self/exe` 附带的 ` (deleted)` 后缀）与启动参数并清理残留更新临时文件；收到 `Restart` 指令后立即释放 IPC 监听器、在 5 秒内优雅收尾 WS 与心跳任务，随后在 Unix 通过 `CommandExt::exec` 原地重启（保持 PID 不变以兼容 `systemd` / `brew services`），在 Windows 以无窗口后台进程拉起并通过 `FLOWLOOM_RESTART_WAIT_IPC` 重试绑定命名管道；Linux 系统包更新下自动适配 `systemd` 重启并等待 `Ping` 就绪。

#### CI/CD 与构建发布流水线

- **新增 `dev` 分支自动滚动预发布通道**（[build.yml](./.github/workflows/build.yml)）：推送至 `dev` 分支时自动以 Release 模式构建三端产物与多架构容器镜像，生成带运行号与短 SHA 的 `dev` 版本号（如 `<version>-dev.<run>.g<sha>`，自动适配 nFPM Linux 发行版包与 WiX MSI 四段式版本号规则），滚动更新 `dev` GitHub Pre-release（自动清理过期旧附件）并推送 `ghcr.io/hualinox/flowloom-{core,web,agent}:dev` 镜像（不覆盖正式版 GitHub Pages、`:latest` 镜像与 Homebrew Tap）。

#### 文档同步

- 完善 [CLI 与守护进程](./docs/agent/CLI与守护进程.md) 与根目录 `README.md` 的 `flowloom update` 命令说明、`dev` 更新通道与系统包管理器协同更新机制文档。

---

## v1.0.2 (2026-12-07)

### 修改了哪些（变更、优化与修复）

#### 文档与仓库展示

- **README 徽标展示**：在根目录 `README.md` 顶部添加 GitHub Actions 构建状态与最新 Release 版本徽标，替代原先正文中的静态版本号文本。

#### Web 管理控制台

- **编辑器补全与悬停弹窗配色**：完善 `monacoSetup` 中 `flowloom-light` 与 `flowloom-dark` 主题的 `editorSuggestWidget`、`list.hover*`、`editorHoverWidget` 及阴影色板，对齐「矿物中性灰 + 石油青」视觉令牌，修复浅色模式下补全选中项文字与图标泛白不可读的问题。
- **界面视觉精简**：移除侧边栏导航激活项（`ConsoleLayout`）与工作流列表、构建历史列表、构建详情头部及 DAG 节点卡片的左侧色条边框设计，保留状态圆点、徽章与微弱底色提示。
- **全局排版与尺寸微调**：将 `html` 根字号设置为 `108%` 并把间距令牌与组件字号、控件高度统一迁移至 `rem` 单位，实现全站无畸变等比略微放大，同步上调 Monaco 脚本编辑器与 xterm.js 终端字体大小。

---

## v1.0.1 (2026-12-06)

### 实现了哪些（新增功能）

#### 容器化与 CI/CD

- **三端容器化支持**
  - 新增 Core、Web 与 Agent 三端独立 `Dockerfile`、`.dockerignore` 及 Web Nginx 模板（`web/nginx.conf.template`）。
  - 新增根目录 `docker-compose.yml` 与 `.env.example`，提供仅包含 Core 的通用容器部署模板，引导对接外部数据库与独立运行的 Agent。
- **GHCR 镜像与 GitHub Pages 自动发布**
  - CI 工作流（`.github/workflows/build.yml`）新增 Core / Web / Agent 多平台 Docker 镜像构建并推送至 GHCR。
  - 发布流程新增独立 `pages` 任务（仅在 `publish=true` 发布模式下启用），自动注入 `VITE_PUBLIC_BASE` 并部署静态前端至 GitHub Pages。

#### 跨源访问与 GitHub Pages 静态托管

- **Core Bearer Token、动态 CORS 与 WS 握手票据**
  - 登录与鉴权中间件新增 `Authorization: Bearer <token>` 支持（保留 HttpOnly Cookie 回退），解决跨源静态托管场景下浏览器 Cookie 受限问题。
  - 新增动态 CORS 白名单配置（`CorsProperties` / `WebFilterConfig`），默认放行 `https://*.github.io`、`localhost` 及实例配置中的 `instance.url`。
  - 新增一次性、30 秒有效的远程终端 WebSocket 握手票据接口（`POST /api/v1/auth/ws-ticket`），消除跨源或受限环境下依赖 Cookie 建立 WebSocket 连接的障碍。
- **Web 动态 API 地址与静态路由适配**
  - 登录页底部新增「API 地址」配置区，默认填充本地开发地址，支持浏览器 `localStorage` 自动持久化（输入失焦、测试连接、登录时保存）、最近 5 条历史地址 `<datalist>` 联想、后端可达性测试以及 HTTPS 页面下访问 HTTP 地址的混合内容警告。
  - 路由切换为 Hash 模式（`createWebHashHistory`），并支持通过 `VITE_PUBLIC_BASE` 配置 GitHub Pages 子路径部署前缀。
  - 鉴权会话与文件访问全面适配跨源 Bearer 模式：自动携带与清理 Token，管理员头像改为带鉴权拉取并管理 Blob URL 生命周期，远程终端在握手前自动申请一次性 WS 票据。

---

### 修改了哪些（变更、优化与修复）

#### 反向代理兼容与长连接保活

- **工作流 SSE 日志流保活与消费重构**
  - Core 端 `WorkflowController` 新增后台保活调度器，每 25 秒向活跃 SSE 日志订阅发送 `:keepalive` 心跳注释帧，防止在 Cloudflare 等反向代理 100 秒空闲超时下被断开连接（含应用关闭时的优雅停机）。
  - Web 端移除原生 `EventSource`，改为基于 `fetch` + `ReadableStream` 的流式 SSE 解析器，以支持动态 API 地址、`Authorization: Bearer` 请求头与异常断流自动重连。
- **远程终端 WebSocket 中继保活与会话清理**
  - Core 端 `AgentTerminalRelayService` 与 `AdminTerminalWsHandler` 新增每 25 秒一次的服务端主动 `Ping`/`Pong` 双向保活探测与活动时间戳追踪，自动清理超过 75 秒无响应或管理员会话已失效的终端中继连接。

---

## v1.0.0 (2026-12-06)

### 实现了哪些（新增功能）

#### Core 控制端

- **单管理员认证与账号管理**
  - 实现单管理员账户模型与首次启动随机初始密码生成，采用 Argon2id 存储密码哈希。
  - 实现基于 HttpOnly Cookie 的内存会话管理与滑动续期，支持登录、注销及会话吊销。
  - 新增管理员账号信息查询与用户名/密码重置接口，重置成功后自动吊销既有会话。
- **首次启动分步引导系统**
  - 实现实例引导状态机（`EDITING` / `UPGRADING` / `INITIALIZED`），并按初始化阶段实施接口访问控制。
  - 实现数据库配置、管理员初始化与实例访问 URL 配置（含后端可达性探测）引导流程，支持 `UPGRADING` 阶段补齐实例 URL。
  - 实现三阶段无副作用数据库预检（连通性、权限、空库与 Flyway 迁移校验），支持 `createIfMissing` 缺失库/文件权限探测与自动创建。
- **多数据库与延迟初始化**
  - 支持 **PostgreSQL**（`>= 14`）与嵌入式 **SQLite**（`>= 3.38`，单写入连接池、WAL 模式与外键约束）。
  - 实现延迟数据源初始化，未完成引导配置时服务可正常启动，首次访问数据库时再执行 Flyway 增量迁移与连接池构建。
- **本地存储与信封加密**
  - 实现标准化 Home 数据目录初始化与线程安全的原子文件读写。
  - 实现基于 KEK/DEK（AES-256-GCM）的本地信封加密，用于持久化保护数据库凭据。
- **Agent 安全注册、通信、远程终端与设备管理**
  - 实现一次性注册凭证签发（`POST /api/v1/agent/add`）与状态轮询接口。
  - 实现基于 X25519 + AES-256-GCM 握手及 Ed25519 挑战验签的设备注册确认流程。
  - 实现加密 WebSocket 主通道心跳与运行态同步（保留 HTTP 保底）、设备组合指纹生成与校验、系统运行态快照持久化，以及默认执行设备标记与管理接口。
  - 实现 Agent 远程登录终端 WebSocket 中继与会话管理。
- **声明式工作流编排、持久化与环境变量体系**
  - 实现基于虚拟线程的工作流调度与执行引擎，支持手动、固定间隔（`INTERVAL`）、Cron（`CRON`）与事件总线（`EVENT`）触发及 `SKIP` / `ALLOW_PARALLEL` 并发重叠策略。
  - 支持 `defineWorkflow(...)` / `step(...)` / `dependsOn` 声明式 DSL 校验、DAG 图元数据解析与步骤轨迹追踪，由服务端统一下发运行时 TypeScript 类型声明（`.d.ts`）。
  - 工作流统一经加密 WebSocket 派发至目标 Agent 执行，支持指定设备（含默认设备自动回退）与按 `agentTags` 标签队列最少负载路由。
  - 新增工作流定义、执行记录与步骤级流式日志数据库持久化（PostgreSQL & SQLite），支持 SSE 实时流推送与 Core 重启后运行态自动恢复对账。
  - 新增 `GLOBAL` 与 `WORKFLOW` 两级明文环境变量持久化与合并解析（`全局 < 工作流 < 单次构建覆盖`），并与内置运行时环境变量 `runtimeEnv` 隔离注入。

#### Agent 终端代理与 CLI（`flowloomd` / `flowloom`）

- **守护进程与跨平台 IPC**
  - 实现守护进程 `flowloomd`（支持 `--home` 指定数据目录）与命令行工具 `flowloom`。
  - 实现跨平台本地 IPC 通信通道（Unix Domain Socket / Windows Named Pipe）。
- **设备注册、密钥安全与标签管理**
  - 实现 `flowloom register` 命令，自动生成 Ed25519 与 X25519 密钥对并完成与 Core 的加密注册握手；为密钥目录与公私钥文件增加 Windows ACL 与 Unix 权限控制。
  - 新增 `flowloom tag` 子命令，支持查看、添加、移除和覆写设备标签并即时同步至 Core。
- **加密 WS 通道、心跳采集与远程终端**
  - 心跳与系统快照（CPU、内存、磁盘、进程数、网络收发速率）迁移至加密 WebSocket 主通道上报，保留 HTTP 保底。
  - 实现 OS 原生鉴权远程终端并接入加密 WS 主通道，支持跨平台交互式终端会话。
- **内嵌 JS 工作流运行时与多线程 DAG 并行执行**
  - 内嵌 Boa ES6 JavaScript 引擎接收 Core 下发任务并执行本地 `shell.run` / `shell.exec`（支持 Windows 代码页自动解码与步骤级流式终端日志实时上报）。
  - 实现基于 `dependsOn` 的多线程动态 DAG 并行调度与步骤上下文/日志隔离。
  - 隔离注入用户配置变量（`env` / `ctx.env`）与内置运行时变量（`runtimeEnv` / `ctx.runtimeEnv`、`FLOWLOOM_*`），并同步注入 `shell` 子进程环境。

#### Web 管理控制台

- **认证、引导与控制台结构**
  - 实现极简黑白灰高对比设计系统、浅/暗双极性主题与简体中文（`zh-CN`）/ 英文（`en-US`）国际化体系。
  - 实现登录页、路由守卫、首次启动分步引导向导（数据库三阶段预检、管理员初始化、实例 URL 校验）及控制台持久化外壳布局与设备 SWR 缓存。
  - 重构控制台概览页与系统设置页，迁移系统基本信息至系统设置并支持在线重置管理员账号与密码。
- **设备监控与远程终端**
  - 实现设备列表、设备注册凭证生成与状态轮询弹窗、默认执行设备展示与切换。
  - 设备详情页展示指纹与实时系统指标快照，集成基于 xterm 的交互式远程登录终端。
- **Buildkite 风格流水线工作台、DAG 流程图与 Monaco IDE**
  - 重构工作流目录页与专属流水线详情工作台，支持构建历史列表（含趋势柱状图与筛选）、Agent 标签队列选择器与「新建构建（New Build）」运行参数/单次环境变量覆盖弹窗。
  - 构建详情页接入基于 SSE 零轮询的实时 ANSI 终端步骤日志面板与结构化输出检视器。
  - 实现可复用的 Buildkite 风格 DAG 流程图画布，支持正交圆角地铁线连线、跨列绕行、上下游全链路血缘高亮、`Canvas / Strip` 切换与缩放拖拽平移；同时接入构建详情页与脚本编辑器实时拓扑预览（点击节点可跳转对应代码行）。
  - 集成 Monaco TypeScript 编辑器（自定义浅/暗主题与括号着色），支持工作流上下文 `WorkflowCustomEnv` 动态声明注入，以及针对 `env.get/has`、`runtimeEnv.get/has`、`triggerTask` 和 `dependsOn` 的智能补全与悬停文档。
- **环境变量管理**
  - 导航栏新增独立「变量管理」一级页面维护全局环境变量；工作流详情页内置专属环境变量 CRUD 与全局继承/覆盖状态预览。

---

### 修改了哪些（变更、优化与修复）

#### 协议与接口调整

- **统一 Agent 鉴权、路由拆分与响应加密**：管理端与设备协议按路由组显式挂载过滤器；统一基于 `X-Agent-Id`、`X-Ephemeral-Pubkey`、`X-Timestamp`、`X-Signature` 进行 Ed25519 验签防重放与 X25519 + HKDF-SHA256 + AES-256-GCM 响应加密。
- **注册凭证安全与流程收敛**：注册 Token 在数据库仅存储 SHA-256 哈希（`token_hash`），待确认挑战合并至 `agent_registration` 表并在确认后核销清空；轮询接口路径规范为 `/api/v1/agent/register/add/{token}/status`。
- **设备元数据与心跳同步**：`config.toml` 新增 `tag` 校验；注册确认与心跳同步上报 `hostname`、`os`、`arch`、`agentVersion` 等不变量与标签，指纹变更时自动刷新服务端记录；心跳间隔收敛为 10 秒。
- **工作流执行模型收敛**：移除 Core 端旧版 Rhino 本地执行及部分冗余宿主接口（如手动发布事件入口、内置密钥库早期原型），统一收口为「Core 调度下发 → Agent 本地执行 `shell`」。

#### 数据库与配置优化

- **多方言数据库支持**：补充 `supportsNetwork`、`supportsCredentials` 能力标识，对齐 PostgreSQL 与 SQLite 两套 Flyway 迁移脚本（涵盖引导、设备、工作流、构建日志与环境变量表）及多方言 UUID/JSON 映射。
- **引导配置体验**：草稿状态摘要对密码返回随机占位符并支持重保存复用；实例访问 URL 默认填充前端代理目标地址。

#### Web 体验与文案修复

- **性能与交互优化**：消除切页闪白；精简编辑器与内置模板冗余示例注释与提示条；优化 Buildkite / GitHub 风格变量管理页面与交互层级。
- **国际化与状态修复**：修复中英文 i18n 文案错乱、转义异常与术语不一致问题；优化数据库预检阶段状态及 SSL 模式说明。

#### 文档同步

- 完善根目录 `README.md` 及 `docs/core/`、`docs/agent/`、`docs/web/` 全套技术与接口说明文档，同步设备指纹算法、鉴权协议、SQLite 支持与工作流执行架构。
