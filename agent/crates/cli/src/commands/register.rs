use agent_core::{IpcAddr, IpcRequest, IpcResponse};
use thiserror::Error;

use crate::ipc::{IpcClientError, send_request};

/// `flowloom register` 子命令执行错误。
#[derive(Debug, Error)]
pub enum RegisterError {
    /// 本地 IPC 通信失败。
    #[error(transparent)]
    Ipc(#[from] IpcClientError),

    /// 守护进程返回注册失败。
    #[error("{0}")]
    Failed(String),

    /// 守护进程返回与注册请求不匹配的响应类型。
    #[error("unexpected IPC response: {0}")]
    UnexpectedResponse(String),
}

/// 执行 `flowloom register`：通过 IPC 通知 `flowloomd` 向 Core 完成设备注册。
pub async fn execute(addr: &IpcAddr, url: String, token: String) -> Result<(), RegisterError> {
    let req = IpcRequest::Register { url, token };
    match send_request(addr, &req).await? {
        IpcResponse::Registered {
            agent_id,
            core_url,
            created_keys,
        } => {
            if created_keys {
                println!(
                    "Registered agent {agent_id} with {core_url} (generated new device keypair)"
                );
            } else {
                println!("Registered agent {agent_id} with {core_url}");
            }
            Ok(())
        }
        IpcResponse::Error { error } => Err(RegisterError::Failed(error)),
        other => Err(RegisterError::UnexpectedResponse(format!("{other:?}"))),
    }
}
