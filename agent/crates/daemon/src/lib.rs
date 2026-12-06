//! Flowloom 守护进程（`flowloomd`）内部库。

pub mod api;
mod cli;
mod config;
mod device;
mod identity;
mod server;
mod terminal;
mod workflow;

pub use api::{ApiError, HeartbeatOutcome, register_with_core, send_heartbeat_or_update};
pub use cli::{Args, CliError};
pub use config::{
    AgentConfig, AgentMetadataConfig, ConfigError, CoreConfig, format_tags_for_core,
    normalize_core_url, normalize_tags,
};
pub use identity::{DeviceIdentity, IdentityError, InitOutcome};
pub use server::run;
