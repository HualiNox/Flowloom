//! Flowloom agent 工作区共享核心库。

pub mod error;
pub mod ipc;
pub mod protocol;

pub use error::IpcError;
pub use ipc::{IpcAddr, IpcListener, IpcStream};
pub use protocol::{IpcRequest, IpcResponse, TagOperation};
