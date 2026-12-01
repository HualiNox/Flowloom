use thiserror::Error;

use crate::IpcAddr;

/// 跨平台本地 IPC 地址准备、监听与 I/O 错误。
#[derive(Debug, Error)]
pub enum IpcError {
    /// 已有守护进程实例占用目标地址。
    #[error("IPC address already in use: {0}")]
    AlreadyInUse(IpcAddr),

    /// 底层系统 I/O 错误。
    #[error("IPC I/O error: {0}")]
    Io(#[from] std::io::Error),
}
