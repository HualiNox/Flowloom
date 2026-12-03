use agent_core::{IpcAddr, IpcError, IpcRequest, IpcResponse, IpcStream};
use thiserror::Error;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

/// 本地 IPC 客户端与 `flowloomd` 通信产生的错误。
#[derive(Debug, Error)]
pub enum IpcClientError {
    /// 连接本地 `flowloomd` 守护进程失败。
    #[error("failed to connect to flowloomd at {addr}: {source} (is flowloomd running?)")]
    ConnectDaemon {
        addr: String,
        #[source]
        source: IpcError,
    },

    /// IPC 通信底层读写失败。
    #[error("IPC I/O error: {0}")]
    Io(#[from] std::io::Error),

    /// IPC 协议消息序列化/反序列化异常。
    #[error("invalid response from flowloomd: {0}")]
    Protocol(String),
}

/// 向本地 `flowloomd` 守护进程发送单条 IPC 请求并等待响应。
pub(crate) async fn send_request(
    addr: &IpcAddr,
    req: &IpcRequest,
) -> Result<IpcResponse, IpcClientError> {
    let stream =
        IpcStream::connect(addr)
            .await
            .map_err(|source| IpcClientError::ConnectDaemon {
                addr: addr.to_string(),
                source,
            })?;

    let (reader, mut writer) = tokio::io::split(stream);
    let payload =
        serde_json::to_string(req).map_err(|err| IpcClientError::Protocol(err.to_string()))?;
    writer.write_all(payload.as_bytes()).await?;
    writer.write_all(b"\n").await?;
    writer.flush().await?;

    let mut line = String::new();
    let n = BufReader::new(reader).read_line(&mut line).await?;
    if n == 0 {
        return Err(IpcClientError::Protocol(
            "flowloomd closed IPC connection without a response".to_string(),
        ));
    }

    serde_json::from_str(&line).map_err(|err| IpcClientError::Protocol(err.to_string()))
}
