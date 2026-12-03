use serde::{Deserialize, Serialize};

/// CLI 与 `flowloomd` 守护进程之间通过本地 IPC 通道传输的单行 JSON 请求。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum IpcRequest {
    /// 探活指令。
    Ping,
    /// 使用管理员下发的 Core URL 与一次性注册 Token 向 Flowloom Core 完成设备注册。
    Register { url: String, token: String },
}

/// `flowloomd` 守护进程返回给 CLI 的单行 JSON 响应。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum IpcResponse {
    /// 探活成功响应。
    Pong,
    /// 设备向 Core 注册完成。
    Registered {
        #[serde(rename = "agentId")]
        agent_id: String,
        #[serde(rename = "coreUrl")]
        core_url: String,
        #[serde(rename = "createdKeys")]
        created_keys: bool,
    },
    /// 请求执行失败。
    Error { error: String },
}
