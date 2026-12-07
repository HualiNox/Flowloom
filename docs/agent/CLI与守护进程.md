# Flowloom Agent CLI 与守护进程设计

本文档说明 Flowloom Agent（`v1.0.0`，Rust 工作区）的工程结构、命令行工具 `flowloom`、守护进程 `flowloomd`、本地跨平台 IPC 协议、本地持久化目录与密钥安全规范、加密 WebSocket 主通道、OS 原生鉴权远程终端以及内嵌 Boa JS 工作流运行时。关于设备向 Core 注册及运行态加密通信的完整协议细节，请配合参阅 [设备注册与安全通道](./设备注册.md) 与 [Core Agent 通信协议与管理接口](../core/Agent通信协议与管理接口.md)。

---

## 1. Workspace 结构与构建产物

Flowloom Agent 采用 Rust 2024 Edition（`resolver = "3"`）单工作区多 Crate 组织，位于 [agent/Cargo.toml](../../agent/Cargo.toml)（统一版本 `1.0.0`）：

| Crate 目录      | 包名 (`package.name`) | 库 / 二进制产物                | 核心职责                                                                                                                                                                |
| :-------------- | :-------------------- | :----------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `crates/core`   | `core`                | 库 `agent_core`                | 共享本地 IPC 协议模型（`IpcRequest` / `IpcResponse`）、跨平台 IPC 地址解析与异步传输抽象（Unix Domain Socket / Windows Named Pipe）、`IpcError`                         |
| `crates/cli`    | `cli`                 | 二进制 `flowloom`（及内部库）  | 用户命令行入口：解析 `register`、`tag` 与 `update` 子命令，连接本地 `flowloomd` 或 GitHub Releases 并输出结果                                                           |
| `crates/daemon` | `daemon`              | 二进制 `flowloomd`（及内部库） | 常驻守护进程：维护本地 Home 目录与设备密钥对、监听本地 IPC 服务、维持加密 WS 主通道、提供 OS 原生鉴权远程终端，并运行内嵌 Boa JS / 多线程 DAG 工作流与 `shell` 执行引擎 |

```mermaid
flowchart LR
    User["运维人员 / 脚本"] -->|"flowloom register / tag / update"| CLI["flowloom (crates/cli)"]
    CLI -->|"本地 IPC (行分隔 JSON)"| Daemon["flowloomd (crates/daemon)"]
    CoreLib["agent_core (crates/core)"] -.->|"IPC 协议与传输抽象"| CLI
    CoreLib -.->|"IPC 协议与传输抽象"| Daemon
    Daemon <-->|"读写 config.toml 与 keys/"| Home["Agent Home (--home)"]
    Daemon <-->|"加密 WS 主通道 + HTTP 保底<br/>心跳 / 终端 / 工作流派发与日志流"| Core["Flowloom Core"]
```

---

## 2. `flowloom` CLI 命令行接口

入口定义在 [main.rs](../../agent/crates/cli/src/main.rs)、[lib.rs](../../agent/crates/cli/src/lib.rs) 与 [args.rs](../../agent/crates/cli/src/args.rs)，支持 `--version` 以及以下子命令：

### 2.1 设备注册：`flowloom register`

```bash
flowloom register --url <URL> --token <TOKEN>
```

- **参数校验**：`--url` 与 `--token` 均不允许为空或纯空白。
- **执行流程**（[register.rs](../../agent/crates/cli/src/commands/register.rs)）：
  1. 解析默认用户态 IPC 地址（`IpcAddr::resolve_default()`）。
  2. 发送 `IpcRequest::Register { url, token }` 至本地 `flowloomd`。
  3. 收到 `IpcResponse::Registered { agent_id, core_url, created_keys }` 后输出注册结果（首次生成密钥对时附带 `(generated new device keypair)` 提示）。

### 2.2 设备标签管理：`flowloom tag`

```bash
# 新增一个或多个标签（支持空格或逗号分隔）
flowloom tag add <TAG>...

# 移除一个或多个标签（别名 rm）
flowloom tag remove <TAG>...
flowloom tag rm <TAG>...

# 整体替换标签，或清空全部标签（别名 replace）
flowloom tag set <TAG>...
flowloom tag set --clear
flowloom tag replace <TAG>...
```

- **标签解析规则**（[args.rs](../../agent/crates/cli/src/args.rs)）：
  - 每个位置参数会按英文逗号 `,` 进一步拆分并去除首尾空白；因此 `flowloom tag add prod,gpu` 与 `flowloom tag add prod gpu` 等价。
  - 拒绝包含控制字符的标签或空标签片段（例如 `a,,b`、仅空白）。
  - `set` / `replace` 要求至少传入一个标签，或显式指定 `--clear`（`--clear` 与位置参数互斥）。
- **执行流程**（[tag.rs](../../agent/crates/cli/src/commands/tag.rs)）：构造 `IpcRequest::UpdateTags { op, tags }` 发送至 `flowloomd`，并根据返回的新标签列表及变更集合 `changed` 输出语义化提示。

### 2.3 自更新与守护进程热重启：`flowloom update`

```bash
# 仅检查是否有可用新版本（默认 stable 通道）
flowloom update --check

# 更新至最新稳定版本，并热重启运行中的 flowloomd（别名 upgrade）
flowloom update
flowloom upgrade

# 切换或更新至 dev 通道最新滚动预发布版本（亦可通过环境变量 FLOWLOOM_UPDATE_CHANNEL=dev 指定）
flowloom update --channel dev --check
flowloom update --channel dev

# 从 dev 通道切回最新稳定版
flowloom update --channel stable

# 切换或固定到指定版本（支持升级与降级，与 --channel 互斥）
flowloom update --version 1.0.2

# 强制重装当前版本或跳过包管理器/容器保护检查；或更新后暂不重启守护进程
flowloom update --force --no-restart
```

- **版本解析、双通道切换与校验**（[update.rs](../../agent/crates/cli/src/commands/update.rs)）：
  - **更新通道（`--channel` / `FLOWLOOM_UPDATE_CHANNEL`）**：默认为 `stable`（优先请求 `releases/latest`，失败时回退至 `releases/latest` 重定向）；指定 `--channel dev` 后请求 `/releases` 选取最新非草稿 Pre-release（兼容滚动 `dev` tag 与语义化预发布 tag），API 受限时回退读取 `releases/download/dev/SHA256SUMS.txt`；支持在 `dev` 与 `stable` 通道间双向切换（含 RPM 段比较与 Windows MSI 同主版本先卸载后重装适配）；`--version` 可直接指定特定版本号。
  - **下载前权限检查**：系统包更新在下载前校验 `root` 权限（`geteuid() == 0`）或 Windows 管理员提权令牌（`TokenElevation`）及包管理器可用性；压缩包更新在下载前校验安装目录写权限，权限不足直接快速失败。
  - 强制下载对应版本的 `SHA256SUMS.txt` 并对目标产物执行 SHA-256 校验，拒绝校验缺失或不匹配的产物。
- **安装环境保护与包管理协同**：
  - 检测到容器环境（`/.dockerenv` 或 `FLOWLOOM_AGENT_IN_DOCKER`）、Homebrew Cellar、Scoop 或 WinGet 目录时默认提示使用对应升级方式并退出（传入 `--force` 可显式覆盖）。
  - **Linux 系统包（`.deb` / `.rpm` / `.pkg.tar.zst`）**：通过 `dpkg-query` / `rpm` / `pacman` 识别归属后，自动下载对应发行版安装包并调用 `apt-get`（回退 `dpkg`）、`dnf`/`yum`（回退 `rpm`）或 `pacman -U` 安装（`systemd` 服务由包脚本自动重启并等待 IPC 就绪）。
  - **Windows `.msi` 安装包**：识别 MSI 安装路径或卸载注册表后，自动下载 `.msi` 并预先重命名移开运行中的 `.exe` 避免文件锁，随后调用 `msiexec.exe` 静默升级/降级/重装并通过 IPC 重启 `flowloomd`。
- **通用压缩包原子替换与热重启**：
  - 对非包管理的 `.tar.gz` / `.zip` 安装，在同目录写入 `.flowloom*.tmp` 临时文件后原子替换 `flowloom` 与 `flowloomd`（失败时回滚；Windows 通过 `.old.<pid>` 改名交换）。
  - 替换完成后（未传入 `--no-restart`）发送 `IpcRequest::Restart` 触发运行中的 `flowloomd` 热重启，并轮询 `IpcRequest::Ping` 等待新实例就绪。

---

## 3. `flowloomd` 守护进程运行机制

### 3.1 启动参数与 Home 目录要求

入口定义在 [daemon/src/cli.rs](../../agent/crates/daemon/src/cli.rs) 与 [daemon/src/server.rs](../../agent/crates/daemon/src/server.rs)：

```bash
flowloomd --home <DIR>
```

- `--home <DIR>` 为**必填参数**（且不能为空或纯空白）。
- 日志采用 `tracing-subscriber`，默认级别为 `info`（可通过 `RUST_LOG` 环境变量覆盖，例如 `RUST_LOG=debug`）。
- HTTP 客户端（[api/client.rs](../../agent/crates/daemon/src/api/client.rs)）固定配置 **30 秒**请求超时与 `pool_max_idle_per_host(0)`（禁用连接池复用），确保 DNS、TLS 证书或代理变化在下一轮调用立即生效。

### 3.2 并发模型、WS 主通道与状态同步策略

`flowloomd` 启动后记录初始可执行文件路径与启动参数（去除 Linux 覆盖替换后 `/proc/self/exe` 可能附带的 ` (deleted)` 后缀），并清理同目录残留的 `.flowloom*.old.*` / `.tmp` 更新文件，随后绑定本地 IPC 监听地址并协作运行：

1. **IPC Server Loop**：接受来自 `flowloom` CLI 的本地连接，串行处理单条行分隔请求。为避免并发修改本地配置或产生竞态，守护进程内部使用 `Arc<Mutex<()>>`（`config_lock`）保护本地注册与配置写入。
2. **加密 WebSocket 主通道（[api/ws.rs](../../agent/crates/daemon/src/api/ws.rs)）**：
   - 已注册设备优先维持到 Core `/api/v1/agent/ws` 的加密长连接，承载心跳与系统快照同步、远程终端会话以及工作流远端运行与步骤流式日志回传，断线自动重连；当 WS 不可用时保留 HTTP `/heartbeat` 与 `/metadata` 保底通道。
3. **心跳后台循环（`heartbeat_loop`）**：
   - 心跳周期常量 `HEARTBEAT_INTERVAL` 为 **10 秒**，并与 Web 控制台的 **30 秒**在线判定窗口相匹配。
   - 借助 `tokio::sync::Notify` 实现**即时唤醒**：当设备注册成功或 `tag` 更新导致本地标签变化时立即同步。
   - **磁盘为权威来源（Authoritative Source）**：每次读取 `{home}/config.toml` 与 `{home}/keys/`；若尚未注册则跳过上报等待唤醒。
   - **系统监控状态复用**：`SystemMonitor`（基于 `sysinfo`）在守护进程生命周期内持久化复用，以便连续计算 CPU 使用率增量与网卡收发速率。
   - **优雅退出与热重启**：监听 `Ctrl+C`（及 Unix `SIGTERM`）实现优雅停机并在 `IpcListener::Drop` 中移除本地 Socket 文件；收到 `IpcRequest::Restart` 后先响应 `Restarting { pid }` 并立即关闭 IPC 监听、在最多 5 秒内收尾 WS 与心跳任务，随后在 Unix 通过 `exec()` 原地替换进程映像（保持 PID 不变以兼容 `systemd` / `brew services`），在 Windows 以无窗口后台分离进程重新拉起并通过 `FLOWLOOM_RESTART_WAIT_IPC` 重试绑定命名管道。

---

## 4. 远程终端与工作流远端执行引擎

### 4.1 OS 原生鉴权远程终端（`terminal/`）

定义于 [terminal/mod.rs](../../agent/crates/daemon/src/terminal/mod.rs)、[terminal/windows.rs](../../agent/crates/daemon/src/terminal/windows.rs)、[terminal/unix.rs](../../agent/crates/daemon/src/terminal/unix.rs) 与 [terminal/login_prompt.rs](../../agent/crates/daemon/src/terminal/login_prompt.rs)：

- 通过 Core 管理员终端中继发起连接后，Agent 在终端内提供交互式账号/密码登录验证并调用操作系统原生鉴权（Windows `LogonUserW` / Unix PAM 校验），成功后拉起对应用户会话的 ConPTY / PTY 交互式终端。

### 4.2 内嵌 Boa JS 运行时与 DAG 并行调度（`workflow/`）

定义于 [workflow/runtime.rs](../../agent/crates/daemon/src/workflow/runtime.rs) 与 [workflow/shell.rs](../../agent/crates/daemon/src/workflow/shell.rs)：

- **JS 运行时**：内嵌 `boa_engine` 在本地独立执行 Core 下发编译后的 ES6 工作流脚本；支持单函数 `run(ctx)`、顺序 `steps` 以及基于 `dependsOn` 的多线程动态 DAG 并行调度，并行分支拥有独立执行上下文与隔离的步骤日志序号。
- **Shell 执行与流式日志**：提供同步 `shell.run(cmd, args, options)` 与 `shell.exec(command, options)`，实时采集 stdout/stderr（在 Windows 平台自动识别控制台代码页解码为 UTF-8）并流式回传 Core。
- **环境变量隔离注入**：
  - 将用户配置变量（`env` / `ctx.env`）与内置运行时变量（`runtimeEnv` / `ctx.runtimeEnv`，涵盖 `FLOWLOOM_RUN_ID`、`FLOWLOOM_TASK_ID`、`FLOWLOOM_WORKFLOW_NAME`、`FLOWLOOM_RUN_NUMBER`、`FLOWLOOM_AGENT_ID`、`FLOWLOOM_AGENT_HOSTNAME`、`FLOWLOOM_AGENT_TAGS`、`FLOWLOOM_TRIGGER_SOURCE`、`FLOWLOOM_CHAIN_DEPTH`、`FLOWLOOM_BUILD_MESSAGE`、`FLOWLOOM_EVENT_TYPE`）分别挂载为冻结只读对象。
  - 执行 `shell` 子进程时按 `runtimeEnv < env < options.env` 顺序注入进程环境。

---

## 5. 本地跨平台 IPC 协议与传输

### 5.1 默认 IPC 地址约定

由 [`IpcAddr::resolve_default()`](../../agent/crates/core/src/ipc/addr.rs) 自动解析当前用户会话隔离的本地地址，无需用户手工指定 `--socket`：

| 平台        | 默认路径 / 命名管道                        | 回退策略                                                                   |
| :---------- | :----------------------------------------- | :------------------------------------------------------------------------- |
| **Linux**   | `$XDG_RUNTIME_DIR/flowloom/flowloomd.sock` | `/tmp/flowloom-<user>/flowloomd.sock`                                      |
| **macOS**   | `$TMPDIR/flowloom/flowloomd.sock`          | `/tmp/flowloom-<user>/flowloomd.sock`                                      |
| **Windows** | `\\.\pipe\flowloom-<user>-flowloomd`       | `<user>` 依次读取 `USERNAME` / `USER`，经安全字符清洗，缺失时回退 `"user"` |

- **Unix 权限与残留清理**（[transport.rs](../../agent/crates/core/src/ipc/transport.rs)）：父目录 `0700`、Socket `0600`；若残留孤立 `.sock` 文件无法连接则自动清理后再绑定。
- **Windows Named Pipe**：首实例启用 `first_pipe_instance(true)` 防止双开冲突；客户端遇 `ERROR_PIPE_BUSY (231)` 在约 2 秒内指数退避重试。

### 5.2 线协议（Wire Protocol）

定义于 [protocol.rs](../../agent/crates/core/src/protocol.rs)，采用 **单行 JSON + 换行符 `\n`** 格式：

| `cmd`         | 字段                                                      | 说明                                                                                     |
| :------------ | :-------------------------------------------------------- | :--------------------------------------------------------------------------------------- |
| `ping`        | 无                                                        | 探活请求（兼容纯文本 `"ping"`）                                                          |
| `register`    | `url: String`, `token: String`                            | 触发守护进程向 Core 完成设备注册并持久化配置与密钥                                       |
| `update_tags` | `op: "add" \| "remove" \| "replace"`, `tags: Vec<String>` | 修改本地 `config.toml` 中的设备标签并触发即时同步                                        |
| `restart`     | 无                                                        | 触发 `flowloomd` 优雅停机并使用磁盘上的新二进制重新拉起自身（返回 `Restarting { pid }`） |

---

## 6. 本地存储结构（`{home}` 目录）与密钥权限

`flowloomd` 在 `--home` 指定目录下维护以下文件：

```text
<agent-home>/
├── config.toml          # 实例连接配置与设备标签（原子写入）
└── keys/                # Unix 0700 / Windows 受限 ACL（仅当前用户与 SYSTEM）
    ├── ed25519.key      # Ed25519 签名私钥（32B raw，无填充 Base64URL，0600 / 受限 ACL）
    ├── ed25519.pub      # Ed25519 签名公钥（32B raw，无填充 Base64URL，0644）
    ├── x25519.key       # X25519 静态密钥交换私钥（32B raw，无填充 Base64URL，0600 / 受限 ACL）
    └── x25519.pub       # X25519 静态密钥交换公钥（32B raw，无填充 Base64URL，0644）
```

### 6.1 `config.toml` 格式与校验约束

由 [config.rs](../../agent/crates/daemon/src/config.rs) 管理，通过临时文件 `.config.toml.tmp.<pid>` + `rename` 原子落盘：

```toml
[core]
url = "https://flowloom.example.com"

[agent]
tag = ["prod", "gpu"]
```

- **`[core].url`**：必须为有效的 `http` 或 `https` URL，且具有合法主机名、不得包含 Query 参数或 `#fragment`；写入前自动移除末尾斜杠 `/`。**一次性注册 Token 绝不写入 `config.toml`。**
- **`[agent].tag`**：每个标签去空白且不可包含逗号 `,` 或控制字符，所有标签以英文逗号连接后的总长度不得超过 **128 字符**（空数组上报 Core 时序列化为 `null`）。

### 6.2 设备密钥对管理

由 [identity.rs](../../agent/crates/daemon/src/identity.rs) 管理：

- 4 个密钥文件均采用 **32 字节原始密钥的无填充 Base64URL（43 个字符）** 文本格式存储，并在读取时校验长度与公钥一致性；私钥文件与 `keys/` 目录在 Unix 强制设置 `0600` / `0700`，在 Windows 自动应用受限用户 ACL。
- **防覆盖保护**：若 `keys/` 目录下仅存在部分密钥文件，初始化将返回 `IdentityError::PartialKeyFiles` 并拒绝覆盖。

---

## 7. 设备元数据与系统状态快照采集

定义于 [device.rs](../../agent/crates/daemon/src/device.rs)：

- **设备元数据（`DeviceMetadata`）**：`hostname`（≤ 255 字符）、`tag`、`agentVersion`（编译期 `CARGO_PKG_VERSION`，当前 `1.0.0`）、`os`、`arch`，与 Core 侧采用完全一致的 SHA-256 指纹编码规则。
- **系统状态快照（`SystemSnapshot`）**：随心跳周期性采集 `cpuUsagePercent`、`memoryTotalBytes` / `memoryUsedBytes`、`diskTotalBytes` / `diskUsedBytes`（去重且优先跳过只读卷）、`processCount`、`networkRxBytes` / `networkTxBytes`（跳过回环网卡）及瞬时收发速率 `networkRxRateBps` / `networkTxRateBps`。
