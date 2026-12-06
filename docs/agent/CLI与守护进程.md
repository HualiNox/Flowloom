# Flowloom Agent CLI 与守护进程设计

本文档说明 Flowloom Agent（Rust 工作区）的工程结构、命令行工具 `flowloom`、守护进程 `flowloomd`、本地跨平台 IPC 协议、本地持久化目录与密钥规范，以及主机元数据与系统快照采集机制。关于设备向 Core 注册及运行态加密通信的完整协议细节，请配合参阅 [设备注册与安全通道](./设备注册.md) 与 [Core Agent 通信协议与管理接口](../core/Agent通信协议与管理接口.md)。

---

## 1. Workspace 结构与构建产物

Flowloom Agent 采用 Rust 2024 Edition（`resolver = "3"`）单工作区多 Crate 组织，位于 [agent/Cargo.toml](../../agent/Cargo.toml)：

| Crate 目录 | 包名 (`package.name`) | 库 / 二进制产物 | 核心职责 |
| :--- | :--- | :--- | :--- |
| `crates/core` | `core` | 库 `agent_core` | 共享本地 IPC 协议模型（`IpcRequest` / `IpcResponse`）、跨平台 IPC 地址解析与异步传输抽象（Unix Domain Socket / Windows Named Pipe）、`IpcError` |
| `crates/cli` | `cli` | 二进制 `flowloom`（及内部库） | 用户命令行入口：解析 `register` 与 `tag` 子命令，连接本地 `flowloomd` 并打印结果 |
| `crates/daemon` | `daemon` | 二进制 `flowloomd`（及内部库） | 常驻守护进程：维护本地 Home 目录与设备密钥对、监听本地 IPC 服务、执行设备注册、标签更新及每 10 秒周期心跳与系统快照上报 |

```mermaid
flowchart LR
    User["运维人员 / 脚本"] -->|"flowloom register / tag"| CLI["flowloom (crates/cli)"]
    CLI -->|"本地 IPC (行分隔 JSON)"| Daemon["flowloomd (crates/daemon)"]
    CoreLib["agent_core (crates/core)"] -.->|"IPC 协议与传输抽象"| CLI
    CoreLib -.->|"IPC 协议与传输抽象"| Daemon
    Daemon <-->|"读写 config.toml 与 keys/"| Home["Agent Home (--home)"]
    Daemon -->|"HTTPS + Ed25519 / X25519 + AES-GCM"| Core["Flowloom Core"]
```

---

## 2. `flowloom` CLI 命令行接口

入口定义在 [main.rs](../../agent/crates/cli/src/main.rs)、[lib.rs](../../agent/crates/cli/src/lib.rs) 与 [args.rs](../../agent/crates/cli/src/args.rs)，支持以下子命令：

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

---

## 3. `flowloomd` 守护进程运行机制

### 3.1 启动参数与 Home 目录要求

入口定义在 [daemon/src/cli.rs](../../agent/crates/daemon/src/cli.rs) 与 [daemon/src/server.rs](../../agent/crates/daemon/src/server.rs)：

```bash
flowloomd --home <DIR>
```

- `--home <DIR>` 为**必填参数**（且不能为空或纯空白）。
- 日志采用 `tracing-subscriber`，默认级别为 `info`（可通过 `RUST_LOG` 环境变量覆盖，例如 `RUST_LOG=debug`）。
- HTTP 客户端（[api/client.rs](../../agent/crates/daemon/src/api/client.rs)）固定配置 **30 秒**请求超时与 `pool_max_idle_per_host(0)`（禁用连接池复用），确保 DNS、TLS 证书或代理变化在下一轮心跳立即生效。

### 3.2 并发模型与状态同步策略

`flowloomd` 启动后绑定本地 IPC 监听地址并创建两个并发协作路径：

1. **IPC Server Loop**：接受来自 `flowloom` CLI 的本地连接，串行处理单条行分隔请求（单连接超时策略由各请求操作本身决定）。为避免并发修改本地配置或产生竞态，守护进程内部使用 `Arc<Mutex<()>>`（`config_lock`）保护本地注册与配置写入。
2. **心跳后台循环（`heartbeat_loop`）**：
   - 心跳周期常量 `HEARTBEAT_INTERVAL` 为 **10 秒**（`tokio::time::sleep(10s)`），并与 Web 控制台的 **30 秒**在线判定窗口（3 倍心跳周期）相匹配。
   - 借助 `tokio::sync::Notify` 实现**即时唤醒**：当设备注册成功或 `tag` 更新导致本地标签发生实际变化时，立即触发一次心跳/元数据同步，无需等待下一个 10 秒周期。
   - **磁盘为权威来源（Authoritative Source）**：每次心跳唤醒时，守护进程都会重新从 `{home}/config.toml` 与 `{home}/keys/` 读取配置与密钥，不在内存中长期缓存 Core URL、标签或密钥；若尚未注册（缺少配置或密钥）则跳过本轮上报并等待下次唤醒。
   - **系统监控状态复用**：`SystemMonitor`（基于 `sysinfo`）在守护进程生命周期内持久化复用，以便连续计算 CPU 使用率增量与网卡收发速率（`networkRxRateBps` / `networkTxRateBps`）。
   - **优雅退出**：监听 `Ctrl+C`（及 Unix `SIGTERM`），触发退出时取消后台心跳循环并在 `IpcListener::Drop` 中清理本地 Socket 文件。

---

## 4. 本地跨平台 IPC 协议与传输

### 4.1 默认 IPC 地址约定

由 [`IpcAddr::resolve_default()`](../../agent/crates/core/src/ipc/addr.rs) 自动解析当前用户会话隔离的本地地址，无需用户手工指定 `--socket`：

| 平台 | 默认路径 / 命名管道 | 回退策略 |
| :--- | :--- | :--- |
| **Linux** | `$XDG_RUNTIME_DIR/flowloom/flowloomd.sock` | `/tmp/flowloom-<user>/flowloomd.sock` |
| **macOS** | `$TMPDIR/flowloom/flowloomd.sock` | `/tmp/flowloom-<user>/flowloomd.sock` |
| **Windows** | `\\.\pipe\flowloom-<user>-flowloomd` | `<user>` 依次读取 `USERNAME` / `USER`，经安全字符清洗，缺失时回退 `"user"` |

- **Unix 权限与残留清理**（[transport.rs](../../agent/crates/core/src/ipc/transport.rs)）：
  - 父目录不存在时以 `0700` 创建；绑定 Socket 后将其文件权限设为 `0600`（仅当前用户可读写）。
  - 启动时若目标 `.sock` 文件已存在，会先尝试异步 `connect` 探测：若连接成功则返回 `IpcError::AlreadyInUse` 防止双开；若为 `ConnectionRefused` 或 `NotFound` 等残留孤立文件，则自动删除旧文件后再绑定。
- **Windows Named Pipe**：首实例启用 `first_pipe_instance(true)` 防止双开冲突；客户端连接遇到 `ERROR_PIPE_BUSY (231)` 时在最多约 2 秒内指数退避重试。

### 4.2 线协议（Wire Protocol）

定义于 [protocol.rs](../../agent/crates/core/src/protocol.rs)，采用 **单行 JSON + 换行符 `\n`** 格式（一请求一响应）：

- **Ping 探活**：兼容纯文本行 `"ping"` 与 JSON `{"cmd":"ping"}`，均返回 `{"status":"pong"}`。
- **请求格式**（`#[serde(tag = "cmd", rename_all = "snake_case")]`）：

| `cmd` | 字段 | 说明 |
| :--- | :--- | :--- |
| `ping` | 无 | 探活请求 |
| `register` | `url: String`, `token: String` | 触发守护进程向 Core 完成设备注册并持久化配置与密钥 |
| `update_tags` | `op: "add" \| "remove" \| "replace"`, `tags: Vec<String>` | 修改本地 `config.toml` 中的设备标签并触发即时元数据同步 |

- **响应格式**（`#[serde(tag = "status", rename_all = "snake_case")]`）：

| `status` | 字段 | 说明 |
| :--- | :--- | :--- |
| `pong` | 无 | 探活响应 |
| `registered` | `agentId: String`, `coreUrl: String`, `createdKeys: bool` | 注册成功，返回 Core 分配的设备 ID 与本次是否新建密钥对 |
| `tags_updated` | `tags: Vec<String>`, `changed?: Vec<String>`（空则省略） | 标签更新后的完整列表与实际变更项 |
| `error` | `error: String` | 操作失败时的可读错误描述 |

---

## 5. 本地存储结构（`{home}` 目录）

`flowloomd` 在 `--home` 指定目录下维护以下文件：

```text
<agent-home>/
├── config.toml          # 实例连接配置与设备标签（原子写入）
└── keys/                # 权限 0700（Unix）
    ├── ed25519.key      # Ed25519 签名私钥（32B raw，无填充 Base64URL，0600）
    ├── ed25519.pub      # Ed25519 签名公钥（32B raw，无填充 Base64URL，0644）
    ├── x25519.key       # X25519 静态密钥交换私钥（32B raw，无填充 Base64URL，0600）
    └── x25519.pub       # X25519 静态密钥交换公钥（32B raw，无填充 Base64URL，0644）
```

### 5.1 `config.toml` 格式与校验约束

由 [config.rs](../../agent/crates/daemon/src/config.rs) 管理，通过临时文件 `.config.toml.tmp.<pid>` + `rename` 原子落盘：

```toml
[core]
url = "https://flowloom.example.com"

[agent]
tag = ["prod", "gpu"]
```

- **`[core].url`**：必须为有效的 `http` 或 `https` URL，且具有合法主机名、不得包含 Query 参数或 `#fragment`；写入前自动移除末尾斜杠 `/`。**一次性注册 Token 绝不写入 `config.toml`。**
- **`[agent].tag`**：若存在 `[agent]` 段则 `tag` 必须为字符串数组；每个标签去空白且不可包含逗号 `,` 或控制字符，所有标签以英文逗号连接后的总长度不得超过 **128 字符**（空数组上报 Core 时序列化为 `null`）。

### 5.2 设备密钥对管理

由 [identity.rs](../../agent/crates/daemon/src/identity.rs) 管理：

- 4 个密钥文件均采用 **32 字节原始密钥的无填充 Base64URL（43 个字符）** 文本格式存储，并在读取时逐一校验长度与公钥一致性（从私钥重新派生 Ed25519 / X25519 公钥并比对 `.pub` 文件，不一致则报错拒绝加载）。
- **防覆盖保护**：若 `keys/` 目录下仅存在部分密钥文件，初始化将返回 `IdentityError::PartialKeyFiles` 并拒绝覆盖，避免意外丢失已注册设备的身份密钥。

---

## 6. 设备元数据与系统状态快照采集

定义于 [device.rs](../../agent/crates/daemon/src/device.rs)，在注册确认（`POST /api/v1/agent/register/confirm`）、心跳（`POST /api/v1/agent/heartbeat`）及标签更新（`PUT /api/v1/agent/metadata`）时复用。

### 6.1 设备元数据与指纹计算

`DeviceMetadata` 包含以下字段（序列化采用 `camelCase`）：

| 字段 | 来源与规则 |
| :--- | :--- |
| `hostname` | 通过原生系统调用（Unix `libc::gethostname` / Windows `GetComputerNameExW`）或环境变量 `COMPUTERNAME` / `HOSTNAME` 获取，截断/限制为 255 字符以内 |
| `tag` | 来自 `config.toml` `[agent].tag`，以英文逗号 `,` 拼接；无标签时为 `null` |
| `agentVersion` | 编译期包版本 `CARGO_PKG_VERSION` |
| `os` | 编译目标平台 `std::env::consts::OS`（如 `macos`、`linux`、`windows`） |
| `arch` | 编译目标架构 `std::env::consts::ARCH`（如 `aarch64`、`x86_64`） |

**设备指纹（`fingerprint`）**：与 Core 侧算法完全一致，按固定字段顺序 `hostname`、`tag`、`agentVersion`、`os`、`arch` 计算 64 位小写十六进制 SHA-256 摘要：每个字段先写入 `fieldName`（UTF-8）+ `0x00`；若字段为 `None` 则追加 `0x00`，若非 `None` 则追加 `0x01` + `u32be(utf8ByteLen)` + `utf8Bytes(value)`（参见 [Agent 通信协议与管理接口](../core/Agent通信协议与管理接口.md#21-设备组合指纹算法computedevicefingerprint)）。

### 6.2 系统状态快照（`SystemSnapshot`）

每次心跳由 `SystemMonitor` 采集当前主机运行指标并随加密心跳体发送给 Core：

| 字段 | 类型 | 采集与计算方式 |
| :--- | :--- | :--- |
| `cpuUsagePercent` | `f64` | 全局 CPU 使用率（尊重 `sysinfo::MINIMUM_CPU_UPDATE_INTERVAL` 最小采样间隔），保留 2 位小数并限制在 `0.0..=100.0` |
| `memoryTotalBytes` | `u64` | 主机物理内存总量（字节） |
| `memoryUsedBytes` | `u64` | 主机已使用物理内存（字节） |
| `diskTotalBytes` | `u64` | 磁盘总容量（按 `disk.name()` 去重累计；若存在可读写磁盘则自动忽略只读挂载卷） |
| `diskUsedBytes` | `u64` | 磁盘已用空间（`total - available`，同上过滤与去重） |
| `processCount` | `usize` | 当前系统进程总数 |
| `networkRxBytes` | `u64` | 累计接收字节数（存在非回环网卡时自动跳过 `lo` / `lo0` / `lo<digits>`） |
| `networkTxBytes` | `u64` | 累计发送字节数（同上过滤回环网卡） |
| `networkRxRateBps` | `u64` | 按两次采样时间差计算的瞬时接收速率（Bytes/s，首次采样无基线时为 `0`） |
| `networkTxRateBps` | `u64` | 按两次采样时间差计算的瞬时发送速率（Bytes/s，首次采样无基线时为 `0`） |
