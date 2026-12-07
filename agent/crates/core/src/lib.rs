//! Flowloom agent 工作区共享核心库。

pub mod error;
pub mod ipc;
pub mod protocol;

pub use error::IpcError;
pub use ipc::{IpcAddr, IpcListener, IpcStream};
pub use protocol::{IpcRequest, IpcResponse, TagOperation};

/// 编译期注入的 Agent 版本号；`dev` 通道构建可通过 `FLOWLOOM_AGENT_VERSION` 覆盖。
pub const AGENT_VERSION: &str = match option_env!("FLOWLOOM_AGENT_VERSION") {
    Some(v) if !v.is_empty() => v,
    _ => env!("CARGO_PKG_VERSION"),
};
