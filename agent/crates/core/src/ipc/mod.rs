//! 跨平台本地 IPC 通道（Linux/macOS 使用 Unix Domain Socket，Windows 使用命名管道）。

mod addr;
mod transport;

pub use addr::IpcAddr;
pub use transport::{IpcListener, IpcStream};
