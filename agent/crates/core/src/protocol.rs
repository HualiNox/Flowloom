use serde::{Deserialize, Serialize};

/// 本地 IPC 更新设备标签的操作类型。
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum TagOperation {
    /// 向现有标签列表追加标签（自动去重）。
    Add,
    /// 从现有标签列表中移除指定标签。
    Remove,
    /// 整体替换整个标签列表（可替换为空列表）。
    Replace,
}

/// CLI 与 `flowloomd` 守护进程之间通过本地 IPC 通道传输的单行 JSON 请求。
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum IpcRequest {
    /// 探活指令。
    Ping,
    /// 使用管理员下发的 Core URL 与一次性注册 Token 向 Flowloom Core 完成设备注册。
    Register { url: String, token: String },
    /// 修改 `{home}/config.toml` 中的设备标签列表。
    UpdateTags { op: TagOperation, tags: Vec<String> },
    /// 触发 `flowloomd` 优雅退出并使用磁盘上的新二进制重新拉起自身（用于自更新后热重启）。
    Restart,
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
    /// 设备标签列表更新完成，返回更新后的权威标签列表及本次实际变更的标签。
    TagsUpdated {
        tags: Vec<String>,
        #[serde(default, skip_serializing_if = "Vec::is_empty")]
        changed: Vec<String>,
    },
    /// `flowloomd` 已接受重启指令并正在重新拉起自身。
    Restarting { pid: u32 },
    /// 请求执行失败。
    Error { error: String },
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrips_tag_update_messages() {
        let req = IpcRequest::UpdateTags {
            op: TagOperation::Add,
            tags: vec!["edge".to_string(), "prod".to_string()],
        };
        let encoded = serde_json::to_string(&req).unwrap();
        assert_eq!(
            encoded,
            r#"{"cmd":"update_tags","op":"add","tags":["edge","prod"]}"#
        );
        assert_eq!(serde_json::from_str::<IpcRequest>(&encoded).unwrap(), req);

        let resp = IpcResponse::TagsUpdated {
            tags: vec!["edge".to_string(), "prod".to_string()],
            changed: vec!["prod".to_string()],
        };
        let encoded_resp = serde_json::to_string(&resp).unwrap();
        assert_eq!(
            encoded_resp,
            r#"{"status":"tags_updated","tags":["edge","prod"],"changed":["prod"]}"#
        );
        assert_eq!(
            serde_json::from_str::<IpcResponse>(&encoded_resp).unwrap(),
            resp
        );

        let unchanged_resp = IpcResponse::TagsUpdated {
            tags: vec!["edge".to_string()],
            changed: Vec::new(),
        };
        let encoded_unchanged = serde_json::to_string(&unchanged_resp).unwrap();
        assert_eq!(
            encoded_unchanged,
            r#"{"status":"tags_updated","tags":["edge"]}"#
        );
        assert_eq!(
            serde_json::from_str::<IpcResponse>(&encoded_unchanged).unwrap(),
            unchanged_resp
        );
    }

    #[test]
    fn roundtrips_restart_messages() {
        let req = IpcRequest::Restart;
        let encoded = serde_json::to_string(&req).unwrap();
        assert_eq!(encoded, r#"{"cmd":"restart"}"#);
        assert_eq!(serde_json::from_str::<IpcRequest>(&encoded).unwrap(), req);

        let resp = IpcResponse::Restarting { pid: 4242 };
        let encoded_resp = serde_json::to_string(&resp).unwrap();
        assert_eq!(encoded_resp, r#"{"status":"restarting","pid":4242}"#);
        assert_eq!(
            serde_json::from_str::<IpcResponse>(&encoded_resp).unwrap(),
            resp
        );
    }
}
