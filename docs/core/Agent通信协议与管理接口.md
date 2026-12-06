# Flowloom Core Agent 通信协议与管理接口说明

本文档说明 Flowloom Core 除注册握手（见 [设备注册.md](../agent/设备注册.md)）之外的 Agent 运行态安全通信通道、心跳与系统状态快照上报、设备指纹同步、设备管理后台接口，以及数据库表结构与迁移历史。

---

## 1. Agent 运行态安全通道（签名鉴权 + 响应加密）

Core 对所有需要身份鉴权的 Agent 端点统一启用前置鉴权过滤器 [`AgentAuthFilter`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/filter/AgentAuthFilter.kt)（`@Order(30)`）与后置响应加密过滤器 [`AgentResponseEncryptionFilter`](../../core/src/main/kotlin/com/mewrix/flowloom/core/agent/filter/AgentResponseEncryptionFilter.kt)（`@Order(40)`）。

### 1.1 受保护端点范围

| 端点 | 用途 | 鉴权阶段校验 `agent` 表存在性 |
| :--- | :--- | :--- |
| `POST /api/v1/agent/register/confirm` | 注册确认 | 否（确认时才写入 `agent` 表） |
| `POST /api/v1/agent/heartbeat` | 心跳与运行态快照上报 | **是**（不存在直接返回 `404 AGENT_NOT_FOUND`） |
| `PUT /api/v1/agent/metadata` | 设备元数据与指纹同步 | **是**（不存在直接返回 `404 AGENT_NOT_FOUND`） |

### 1.2 请求验签与响应加密流程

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

    Agent->>Core: POST /api/v1/agent/heartbeat<br/>Headers: X-Agent-Id, X-Ephemeral-Pubkey, X-Timestamp, X-Signature<br/>Body: { fingerprint, snapshot }
    Core->>Core: AgentAuthFilter 验签并校验设备已注册
    Core->>DB: SELECT agent WHERE id = agentId
    alt fingerprint 与服务端不一致
        Core-->>Agent: 409 Conflict (加密响应)<br/>明文: { code: "FINGERPRINT_MISMATCH" }
        Note over Agent: 采集最新设备元数据并签名发送更新请求
        Agent->>Core: PUT /api/v1/agent/metadata<br/>Headers: X-Agent-Id, X-Ephemeral-Pubkey, X-Timestamp, X-Signature<br/>Body: { hostname?, tag?, agentVersion?, os?, arch? }
        Core->>Core: 重新计算 fingerprint 并刷新 updated_at & last_heartbeat_at
        Core->>DB: UPDATE agent SET ..., fingerprint = ..., updated_at = now, last_heartbeat_at = now
        Core-->>Agent: 200 OK (加密响应)<br/>明文: { code: "OK", data: AgentResponse }
    else fingerprint 一致
        Core->>DB: UPDATE agent SET last_heartbeat_at = now<br/>UPSERT agent_snapshot (...)
        Core-->>Agent: 200 OK (加密响应)<br/>明文: { code: "OK", data: { agentId, lastHeartbeatAt } }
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

## 3. Agent 通信接口（Agent → Core）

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
- **响应（200 OK，加密二进制流）**：解密后明文 JSON 为：

```json
{
  "code": "OK",
  "data": {
    "agentId": "xYz91A...43chars_Base64URL",
    "lastHeartbeatAt": "2026-12-04T00:40:00Z"
  }
}
```

- **异常响应**：指纹不一致返回 `409 FINGERPRINT_MISMATCH`（加密响应）；请求格式非法返回 `400 BAD_REQUEST`（加密响应）；设备不存在返回 `404 AGENT_NOT_FOUND`。

### 3.2 更新设备元数据与重新计算指纹

- **接口**：`PUT /api/v1/agent/metadata`
- **鉴权**：`AgentAuthFilter` + `AgentResponseEncryptionFilter`
- **请求体（`application/json`）**：

```json
{
  "hostname": "edge-node-01",
  "tag": "edge,prod",
  "agentVersion": "0.1.0",
  "os": "linux",
  "arch": "x86_64"
}
```

- **约束**：各字段均为可选，不含 ISO 控制字符，去首尾空白后长度限制为：`hostname` ≤ 255、`tag` ≤ 128、`agentVersion`/`os`/`arch` ≤ 64（空白串转为 `null`）。
- **行为与响应（200 OK，加密二进制流）**：重算 `fingerprint`，更新 `agent` 表及 `updated_at`、`last_heartbeat_at`，并返回最新 `AgentResponse`（含关联的最新快照 `snapshot`）。

---

## 4. 设备管理接口（Web 管理端 → Core）

以下接口均受 `BootstrapFilter` 与 `AuthFilter` 保护（要求实例已初始化且管理员已登录），响应头固定 `Cache-Control: no-store`，返回明文 JSON。

### 4.1 查询已注册设备列表

- **接口**：`GET /api/v1/agent`
- **行为**：按 `created_at DESC, id ASC` 返回所有已注册设备，并批量关联每个设备的最新 `agent_snapshot`。
- **响应示例（200 OK）**：

```json
{
  "code": "OK",
  "data": {
    "agents": [
      {
        "id": "xYz91A...43chars_Base64URL",
        "hostname": "edge-node-01",
        "tag": "edge,prod",
        "agentVersion": "0.1.0",
        "os": "linux",
        "arch": "x86_64",
        "fingerprint": "...",
        "createdAt": "2026-12-02T12:00:00Z",
        "updatedAt": "2026-12-04T00:10:00Z",
        "lastHeartbeatAt": "2026-12-04T00:40:00Z",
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
          "networkTxRateBps": 10240,
          "updatedAt": "2026-12-04T00:40:00Z"
        }
      }
    ]
  }
}
```

### 4.2 查询单个设备详情

- **接口**：`GET /api/v1/agent/{agentId}`
- **校验**：`agentId` 长度 `1..64` 且仅允许 Base64URL 字符集（`A-Z`、`a-z`、`0-9`、`-`、`_`），否则返回 `400 INVALID_AGENT_ID`；不存在返回 `404 AGENT_NOT_FOUND`。
- **响应**：`200 OK`，`data` 为单个 `AgentResponse`（结构同列表项）。

### 4.3 删除已注册设备

- **接口**：`DELETE /api/v1/agent/{agentId}`
- **行为**：删除 `agent` 表记录（通过外键 `ON DELETE CASCADE` 自动级联删除 `agent_snapshot` 记录），并清理该 `agentId` 在 `agent_registration` 表中遗留的未核销挑战绑定。
- **响应**：成功返回 `200 OK { "code": "OK" }`；`agentId` 格式非法返回 `400 INVALID_AGENT_ID`，不存在返回 `404 AGENT_NOT_FOUND`。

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
