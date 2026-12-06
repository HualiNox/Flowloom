# Flowloom Core Agent 通信协议与管理接口说明

本文档说明 Flowloom Core（`v1.0.0`）除注册握手（见 [设备注册.md](../agent/设备注册.md)）之外的 Agent 运行态安全通信通道（加密 WebSocket 主通道 + HTTP 保底）、心跳与系统状态快照上报、设备指纹同步、远程终端与工作流中继、设备管理后台接口，以及数据库表结构与迁移历史。

---

## 1. Agent 运行态安全通道（WS 主通道 + HTTP 签名/加密保底）

### 1.1 加密 WebSocket 主通道（`/api/v1/agent/ws`）

Core 在 [`AgentWsConfig`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/ws/AgentWsConfig.kt) 中挂载 `/api/v1/agent/ws`，由 [`AgentWsHandshakeInterceptor`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/ws/AgentWsHandshakeInterceptor.kt) 与 [`AgentWsHandler`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/ws/AgentWsHandler.kt) 维护与在线 Agent 的全双工加密长连接（[`AgentWsRegistry`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/ws/AgentWsRegistry.kt)）：

- 承载**实时心跳与系统快照同步**、**管理员远程登录终端中继**以及**工作流远端执行派发、取消与步骤级流式日志回传**。
- 在线状态判定优先结合 WS 活跃连接与最新心跳时间窗口（`lastHeartbeatAt`）。

### 1.2 受保护 HTTP 端点范围（`AgentAuthFilter` + `AgentResponseEncryptionFilter`）

Core 对以下 Agent HTTP 协议端点启用前置鉴权过滤器 [`AgentAuthFilter`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/filter/AgentAuthFilter.kt)（`@Order(30)`）与后置响应加密过滤器 [`AgentResponseEncryptionFilter`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/filter/AgentResponseEncryptionFilter.kt)（`@Order(40)`）：

| 端点 | 用途 | 鉴权阶段校验 `agent` 表存在性 |
| :--- | :--- | :--- |
| `POST /api/v1/agent/register/confirm` | 注册确认 | 否（确认时才写入 `agent` 表） |
| `POST /api/v1/agent/heartbeat` | 心跳与运行态快照上报（HTTP 保底） | **是**（不存在直接返回 `404 AGENT_NOT_FOUND`） |
| `PUT /api/v1/agent/metadata` | 设备元数据与指纹同步（HTTP 保底） | **是**（不存在直接返回 `404 AGENT_NOT_FOUND`） |

### 1.3 HTTP 请求验签与响应加密流程

1. **请求头校验（`AgentAuthFilter`）**：
   - 必须提供非空 HTTP 请求体（`rawBody`）；
   - `X-Timestamp`：十进制 Unix 秒级时间戳，与服务端时间差不得超过 `flowloom.agent.register-timestamp-skew`（默认 `5m`），否则返回 `400 INVALID_REQUEST_TIMESTAMP`；
   - `X-Ephemeral-Pubkey`：32 字节 X25519 公钥（Base64URL 无填充，禁止全零），否则返回 `400 INVALID_PUBLIC_KEY`；
   - `X-Signature`：64 字节 Ed25519 签名（Base64URL 无填充），否则返回 `400 INVALID_SIGNATURE`；
   - `X-Agent-Id`：32 字节 Ed25519 公钥（Base64URL 无填充，通过 RFC 8032 全曲线校验），否则返回 `400 INVALID_PUBLIC_KEY`；
   - 使用 `X-Agent-Id` 对应的 Ed25519 公钥对**原始 HTTP 请求体字节流 `rawBody`** 执行 `Ed25519.verify`，失败返回 `400 INVALID_SIGNATURE`；
   - 对于 `/heartbeat` 与 `/metadata`，额外查询 `agentMapper.existsById(canonicalAgentId)`；数据库异常兜底返回 `500 INTERNAL_ERROR`，未找到返回 `404 AGENT_NOT_FOUND`。
2. **响应体加密（`AgentResponseEncryptionFilter`）**：
   - 当下游控制器返回非空响应体时，使用请求属性中的 `X-Ephemeral-Pubkey`（$Q_{\text{client}}$）生成服务端临时 X25519 密钥对 $(d_{\text{server}}, Q_{\text{server}})$；
   - 派生 AES-256 密钥：`HKDF-SHA256(IKM=X25519(d_server, Q_client), salt=Q_client||Q_server, info="flowloom-s2c-v1")`；
   - 生成 12 字节随机 `X-Nonce`，以 `AES-256-GCM`（无 AAD）加密原始 JSON 响应字节流；
   - 设置响应头 `X-Server-Pubkey`、`X-Nonce`、`Cache-Control: no-store` 与 `Content-Type: application/octet-stream`，输出二进制密文 `ciphertext || tag(16 bytes)`。

> 注：被 `AgentAuthFilter` 直接拦截返回的错误响应（例如 `401`/`400`/`404`/`500`）为**明文 JSON**；进入控制器后返回的业务状态与错误（如 `200 OK`、`409 FINGERPRINT_MISMATCH`、`400 BAD_REQUEST`）均会经过 `AgentResponseEncryptionFilter` 加密为二进制流。

---

## 2. 心跳上报与设备指纹同步流程

```mermaid
sequenceDiagram
    autonumber
    participant Agent as Flowloom Agent
    participant Core as Flowloom Core
    participant DB as Database

    Agent->>Core: WS Heartbeat 或 POST /api/v1/agent/heartbeat<br/>Body: { fingerprint, snapshot }
    Core->>Core: 验签/通道鉴权并校验设备已注册
    Core->>DB: SELECT agent WHERE id = agentId
    alt fingerprint 与服务端不一致
        Core-->>Agent: 409 Conflict / FINGERPRINT_MISMATCH
        Note over Agent: 采集最新设备元数据并同步更新请求
        Agent->>Core: WS Metadata 或 PUT /api/v1/agent/metadata<br/>Body: { hostname?, tag?, agentVersion?, os?, arch? }
        Core->>Core: 重新计算 fingerprint 并刷新 updated_at & last_heartbeat_at
        Core->>DB: UPDATE agent SET ..., fingerprint = ..., updated_at = now, last_heartbeat_at = now
        Core-->>Agent: 200 OK (AgentResponse)
    else fingerprint 一致
        Core->>DB: UPDATE agent SET last_heartbeat_at = now<br/>UPSERT agent_snapshot (...)
        Core-->>Agent: 200 OK ({ agentId, lastHeartbeatAt })
    end
```

### 2.1 设备组合指纹算法（`computeDeviceFingerprint`）

Core（[`AgentService.computeDeviceFingerprint`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/AgentService.kt)）与 Agent 端采用完全一致的 SHA-256 编码规则计算 64 位小写十六进制指纹：

- 参与字段及固定顺序：`hostname`、`tag`、`agentVersion`、`os`、`arch`（经 `trim()` 处理，空白串归一化为 `null`）；
- 逐字段追加至 SHA-256 摘要：
  - `fieldName`（UTF-8） + `0x00`
  - 当值为 `null` 时追加 `0x00`；
  - 当值非 `null` 时追加 `0x01` + `u32be(utf8Bytes.size)` + `utf8Bytes`。

---

## 3. Agent 通信接口（Agent → Core HTTP 协议）

### 3.1 设备心跳与快照上报

- **接口**：`POST /api/v1/agent/heartbeat`
- **鉴权**：`AgentAuthFilter` + `AgentResponseEncryptionFilter`
- **请求体（`application/json`）**：

```json
{
  "fingerprint": "64位小写十六进制SHA-256摘要",
  "snapshot": {
    "cpuUsagePercent": 12.34,
    "memoryTotalBytes": 17179869184,
    "memoryUsedBytes": 8589934592,
    "diskTotalBytes": 500107862016,
    "diskUsedBytes": 214748364800,
    "processCount": 245,
    "networkRxBytes": 104857600,
    "networkTxBytes": 52428800,
    "networkRxRateBps": 20480,
    "networkTxRateBps": 10240
  }
}
```

- **字段校验约束**：
  - `fingerprint`：不含 ISO 控制字符，去首尾空白并转小写后必须为 64 位十六进制串；
  - `snapshot.cpuUsagePercent`：有限浮点数且 `0.0 <= cpuUsagePercent <= 100.0`；
  - 其余内存、磁盘、进程数、流量与速率字段均必须 `>= 0`。
- **异常响应**：指纹不一致返回 `409 FINGERPRINT_MISMATCH`；请求格式非法返回 `400 BAD_REQUEST`；设备不存在返回 `404 AGENT_NOT_FOUND`。

### 3.2 更新设备元数据与重新计算指纹

- **接口**：`PUT /api/v1/agent/metadata`
- **鉴权**：`AgentAuthFilter` + `AgentResponseEncryptionFilter`
- **请求体（`application/json`）**：

```json
{
  "hostname": "edge-node-01",
  "tag": "edge,prod",
  "agentVersion": "1.0.0",
  "os": "linux",
  "arch": "x86_64"
}
```

- **约束**：各字段均为可选，不含 ISO 控制字符，去首尾空白后长度限制为：`hostname` ≤ 255、`tag` ≤ 128、`agentVersion`/`os`/`arch` ≤ 64（空白串转为 `null`）。
- **行为与响应（`200 OK`，加密二进制流）**：重算 `fingerprint`，更新 `agent` 表及 `updated_at`、`last_heartbeat_at`，并返回最新 `AgentResponse`。

---

## 4. 设备管理、默认设备与远程终端接口（Web 管理端 → Core）

以下接口均位于 [`AgentAdminController`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/AgentAdminController.kt)（`/api/v1/agents`）与 [`AgentWsConfig`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/ws/AgentWsConfig.kt)，受 `BootstrapFilter` 与管理员会话鉴权保护：

| 方法与路径 | 说明 |
| :--- | :--- |
| `POST /api/v1/agents/registrations` | 签发一次性 Agent 注册凭证（返回 `token`、`expiresAt` 与 `serverUrl`） |
| `GET /api/v1/agents/registrations/{token}/status` | 轮询一次性注册凭证状态（`PENDING` / `USED` / `EXPIRED`） |
| `GET /api/v1/agents` | 按 `created_at DESC, id ASC` 查询全部已注册设备，附带 `online`、`wsConnected`、`isDefault` 与最新 `snapshot` |
| `GET /api/v1/agents/{agentId}` | 查询单个设备详情（`agentId` 仅允许 `1..64` 位 Base64URL 字符） |
| `DELETE /api/v1/agents/{agentId}` | 删除设备（外键级联删除 `agent_snapshot`，并清理未核销挑战记录） |
| `GET /api/v1/agents/default` | 查询当前配置的默认执行设备 |
| `PUT /api/v1/agents/default` | 通过请求体 `{ "agentId": "..." }` 设置或清除默认执行设备 |
| `PUT /api/v1/agents/{agentId}/default` | 将路径参数指定的已注册设备设为默认执行设备 |
| `DELETE /api/v1/agents/default` | 清除默认执行设备配置 |
| `WS /api/v1/agents/{agentId}/terminal/ws` | 建立管理员与目标在线 Agent 的交互式远程登录终端会话中继（[`AgentTerminalRelayService`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/terminal/AgentTerminalRelayService.kt)） |

---

## 5. 数据库表结构与 Flyway 迁移历史

Core 为受支持的数据库分别维护迁移脚本，语义与约束完全对齐：
- PostgreSQL：`core/src/main/resources/db/migration/postgresql/`（原生 `UUID` 与 `TIMESTAMPTZ`）
- SQLite：`core/src/main/resources/db/migration/sqlite/`（`TEXT` UUID、Unix 毫秒 `INTEGER` 时间戳与 `0`/`1` 布尔值，配合连接级 `PRAGMA foreign_keys = ON`）

| 迁移版本 | 说明 |
| :--- | :--- |
| `V1796039186` | 创建 `agent_registration` 表及未核销过期查询部分索引 `idx_agent_registration_pending_expired_at` |
| `V1796200975` | 将 `agent_registration.token` 重命名为 `token_hash`（`VARCHAR(64)` / `TEXT`），改为保存 SHA-256 十六进制摘要 |
| `V1796212936` | 创建 `agent` 表（`id` 主键与 `created_at`） |
| `V1796217625` | 为 `agent_registration` 增加 `agent_id`、`challenge` 字段及部分索引 `idx_agent_registration_pending_agent_id` |
| `V1796277224` | 为 `agent` 表补充 `hostname`、`tag`、`agent_version`、`os`、`arch`、`updated_at` |
| `V1796278298` | 为 `agent` 表补充设备组合指纹 `fingerprint`（`VARCHAR(64)` / `TEXT`） |
| `V1796278652` | 为 `agent` 表补充 `last_heartbeat_at` |
| `V1796289000` | 创建 `agent_snapshot` 表（`agent_id` 主键外键级联删除，保存 CPU、内存、磁盘、进程数、网络收发累计值及速率与 `updated_at`） |
| `V1796295000` | 为 `agent` 表增加 `is_default` 标记（唯一部分索引保证全局至多一台默认执行设备） |
| `V1796600000` | 创建 `workflow_definition`、`workflow_run` 与 `workflow_step_log` 表，持久化工作流编排、构建记录与步骤流式日志 |
| `V1796650000` | 创建 `workflow_variable` 表，持久化 `GLOBAL` 与 `WORKFLOW` 作用域明文环境变量 |

---

## 6. Agent 模块业务错误码汇总

| HTTP 状态码 | 错误码 `code` | 触发场景 |
| :--- | :--- | :--- |
| `400` | `BAD_REQUEST` | 请求体为空、JSON 反序列化失败、快照数值非法、指纹格式非法或元数据字段超限/含控制字符 |
| `400` | `INVALID_REGISTRATION_TOKEN` | 临时注册 token 格式非法、不存在、已使用或已过期 |
| `400` | `INVALID_REQUEST_TIMESTAMP` | `X-Timestamp` 缺失、格式非法或超出 `register-timestamp-skew` 窗口 |
| `400` | `INVALID_REQUEST_NONCE` | `/register` 的 `X-Nonce` 缺失、格式/长度非法或在窗口期内重复提交 |
| `400` | `INVALID_PUBLIC_KEY` | `X-Ephemeral-Pubkey` 或 `X-Agent-Id` 缺失、长度非 32 字节、曲线校验失败或共享秘密全零 |
| `400` | `INVALID_SIGNATURE` | `X-Signature` 缺失、非 64 字节或 Ed25519 验签失败 |
| `400` | `INVALID_CHALLENGE` | 待确认挑战不存在、已过期、不匹配或已被并发消费 |
| `400` | `INVALID_AGENT_ID` | 路径参数 `{agentId}` 长度或 Base64URL 字符格式非法 |
| `404` | `AGENT_NOT_FOUND` | 设备不存在（运行态鉴权、详情查询或删除） |
| `409` | `FINGERPRINT_MISMATCH` | 心跳上报的设备指纹与服务端记录不一致，要求 Agent 调用 `PUT /api/v1/agent/metadata` 更新 |
