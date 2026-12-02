//! Flowloom 守护进程（`flowloomd`）内部库。

mod cli;
mod config;
mod daemon;
mod error;
mod identity;

pub use cli::Args;
pub use config::{AgentConfig, CoreConfig, normalize_core_url};
pub use daemon::run;
pub use error::{CliError, ConfigError, IdentityError};
pub use identity::{DeviceIdentity, InitOutcome};
