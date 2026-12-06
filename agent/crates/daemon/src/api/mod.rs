//! 与 Flowloom Core 交互的 HTTP 与 WebSocket API 模块（传输层加密签名、错误码与各业务端点）。

pub mod client;
pub mod error;
pub mod heartbeat;
pub mod metadata;
pub mod register;
pub mod ws;

pub use client::build_http_client;
pub use error::ApiError;
pub use heartbeat::{HeartbeatOutcome, send_heartbeat_or_update};
pub use register::{register_with_core, validate_token};
pub use ws::build_ws_http_client;
