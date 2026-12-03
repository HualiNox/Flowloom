//! Flowloom 守护进程（`flowloomd`）内部库。

mod cli;
mod config;
mod daemon;
mod error;
mod heartbeat;
mod identity;
mod register;

pub use cli::Args;
pub use config::{
    AgentConfig, AgentMetadataConfig, CoreConfig, format_tags_for_core, normalize_core_url,
    normalize_tags,
};
pub use daemon::run;
pub use error::{CliError, ConfigError, IdentityError, RegistrationError};
pub use identity::{DeviceIdentity, InitOutcome};
pub use register::register_with_core;
