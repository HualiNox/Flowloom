# Flowloom

[![Build & Release](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml/badge.svg?branch=release)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Release](https://img.shields.io/github/v/release/HualiNox/Flowloom?label=release&color=0f766e)](https://github.com/HualiNox/Flowloom/releases/latest)

Flowloom 是一个面向跨平台主机设备编排、远程终端与声明式流水线执行的轻量级控制系统，包含 **Core 控制端（Kotlin / Spring Boot）**、**Agent 终端代理与 CLI（Rust）** 以及 **Web 管理控制台（Vue 3 / TypeScript）**。

## Docker 快速部署（Core 控制端）

仓库根目录的 [docker-compose.yml](./docker-compose.yml) 仅用于启动 **Flowloom Core 控制端**（数据库类型选择与连接、管理员初始化及 Agent 注册均在启动后通过控制台引导完成，无需预先配置数据库服务）。

### 1. 需要下载哪些文件

无需克隆整个仓库，只需创建一个部署目录并下载以下文件：

- 必选：[docker-compose.yml](./docker-compose.yml) —— Core 容器编排文件
- 可选：[`.env.example`](./.env.example) —— 环境变量模板（需重命名为 `.env`；若全部保持默认配置可不下载）

```bash
mkdir -p flowloom && cd flowloom
curl -fsSLO https://raw.githubusercontent.com/HualiNox/Flowloom/release/docker-compose.yml
curl -fsSL https://raw.githubusercontent.com/HualiNox/Flowloom/release/.env.example -o .env
```

### 2. 需要修改哪些配置

按实际部署需求编辑 `.env`（未设置时均会自动回退到默认值）：

| 变量名                                   | 默认值                                  | 说明与修改建议                                                                             |
| ---------------------------------------- | --------------------------------------- | ------------------------------------------------------------------------------------------ |
| `FLOWLOOM_CORE_IMAGE`                    | `ghcr.io/hualinox/flowloom-core:latest` | Core 镜像地址与版本标签，生产环境建议固定为具体版本（如 `:1.0.1`）                         |
| `FLOWLOOM_CORE_PORT`                     | `8080`                                  | 宿主机对外映射端口，如 `8080` 已被占用可改为其他端口                                       |
| `TZ`                                     | `Asia/Shanghai`                         | 容器时区，影响日志时间戳与 Cron 调度触发时间                                               |
| `FLOWLOOM_JAVA_OPTS`                     | `-Xms256m -Xmx512m`                     | Core JVM 内存参数，可根据宿主机可用内存调整                                                |
| `FLOWLOOM_SESSION_TIMEOUT`               | `30m`                                   | Web 管理员登录会话超时时间（支持 `m` / `h` 等 Spring Duration 格式）                       |
| `FLOWLOOM_SESSION_SECURE_COOKIE`         | `false`                                 | 是否为会话 Cookie 添加 `Secure` 标记；通过 **HTTPS 反向代理**对外提供服务时建议改为 `true` |
| `FLOWLOOM_EXECUTION_MAX_CONCURRENT_RUNS` | `64`                                    | Core 同时允许调度的最大并发工作流运行数                                                    |

> **数据持久化说明**：`docker-compose.yml` 默认挂载命名卷 `flowloom_core_data` 到容器内 `/data`（对应 `FLOWLOOM_LAUNCH_HOME=/data`），用于持久化保存信封加密密钥、引导配置及 SQLite 数据文件（若引导时选择外部 PostgreSQL，也可随时切换）。

### 3. 启动与读取初始密码

```bash
# 启动 Core 控制端
docker compose up -d

# 查看启动日志（日志会提示初始密码文件路径，不直接输出明文）
docker compose logs -f core

# 快速读取首次启动生成的随机管理员初始密码（默认用户名：admin，追加换行避免与命令行提示符混在一行）
docker compose exec core sh -c 'cat /data/secrets/initialAdminPassword && echo'
# 或直接通过容器名读取
docker exec flowloom-core sh -c 'cat /data/secrets/initialAdminPassword && echo'
```

> 首次引导确认或重置管理员账号密码后，`/data/secrets/initialAdminPassword` 会自动删除。

启动完成后：

1. **打开 Web 控制台**：可直接使用托管在 GitHub Pages 的静态控制台（`https://hualinox.github.io/Flowloom/`），在底部「API 地址」填入 Core 的访问地址（如 `http://localhost:8080` 或反向代理后的 HTTPS 域名）完成引导与登录；如需自托管前端，也可单独运行 `ghcr.io/hualinox/flowloom-web:latest`（通过 `CORE_UPSTREAM` 指向 Core 地址）。
2. **接入 Agent 节点**：在目标主机按下方方式安装并注册 Agent；如需以容器运行 Agent，也可使用 `ghcr.io/hualinox/flowloom-agent:latest`（支持通过 `FLOWLOOM_CORE_URL`、`FLOWLOOM_REGISTER_TOKEN`、`FLOWLOOM_AGENT_TAGS` 自动注册并绑定标签）。

## Agent 安装与守护进程管理

每次发布均会在 GitHub Release 提供多平台压缩包与包管理器产物（含 `SHA256SUMS.txt`）。

### Linux（systemd 发行版：`amd64` / `arm64`）

提供 `.deb`（Debian / Ubuntu）、`.rpm`（RHEL / Fedora / CentOS / Rocky）、`.pkg.tar.zst`（Arch Linux）与 `PKGBUILD`，安装包内置 `flowloomd.service` 并通过 `systemd` 自动启用与托管 `flowloomd`（数据目录 `/var/lib/flowloom`，配置文件 `/etc/default/flowloom`）：

```bash
# Debian / Ubuntu
sudo apt install ./flowloom-agent_<version>_amd64.deb

# Fedora / RHEL / Rocky
sudo dnf install ./flowloom-agent-<version>-1.x86_64.rpm

# Arch Linux
sudo pacman -U ./flowloom-agent-<version>-1-x86_64.pkg.tar.zst

# 查看服务状态并注册到 Core
sudo systemctl status flowloomd
sudo flowloom register --url <CORE_URL> --token <REGISTER_TOKEN>
```

### macOS（Homebrew Tap：Apple Silicon & Intel）

macOS 通过 Homebrew Tap 分发双架构产物并使用 `brew services` 管理守护进程（Release 同时附带生成的 `flowloom-agent.rb`；在仓库 Secrets 配置 `HOMEBREW_TAP_TOKEN` 后会在发布时自动同步至 `HualiNox/homebrew-tap`）：

```bash
brew tap HualiNox/tap
brew install flowloom-agent
brew services start flowloom-agent
flowloom register --url <CORE_URL> --token <REGISTER_TOKEN>
```

### Windows（`.msi` / `.zip` / Scoop / WinGet）

- **安装包 / 压缩包**：提供 `flowloom-agent-<version>-windows-x86_64.msi`（自动安装至 `C:\Program Files\Flowloom` 并加入系统 `PATH`）与便携版 `.zip`。
- **包管理器清单**：Release 附件自动生成 `flowloom-agent.json`（Scoop）与 `HualiNox.FlowloomAgent*.yaml`（WinGet Portable）清单，可直接用于本地安装或同步至对应软件源。
- **后台运行建议**：可通过计划任务在当前用户登录时静默拉起 `flowloomd`，再在同一用户终端执行注册：

```powershell
# 注册登录后后台自动启动的计划任务（也可先直接启动测试）
$action = New-ScheduledTaskAction -Execute "flowloomd.exe" -Argument "--home `"$env:LOCALAPPDATA\Flowloom`""
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
Register-ScheduledTask -TaskName "FlowloomAgent" -Action $action -Trigger $trigger
Start-ScheduledTask -TaskName "FlowloomAgent"

# 注册到 Flowloom Core
flowloom register --url <CORE_URL> --token <REGISTER_TOKEN>
```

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
