//! Flowloom 命令行工具（`flowloom`）内部库。

pub mod args;
pub mod commands;
pub mod ipc;

use std::env;
use std::process::ExitCode;

use agent_core::IpcAddr;

pub use args::{Args, ArgsError, Command, TagAction, UpdateChannel};
pub use commands::{CliError, dispatch as execute_with_addr};
pub use ipc::IpcClientError;

/// `flowloom` CLI 主入口：解析命令并分发至对应子命令处理模块。
pub async fn run() -> ExitCode {
    match execute().await {
        Ok(()) => ExitCode::SUCCESS,
        Err(CliError::Args(ArgsError::HelpOrVersion(clap_err))) => {
            let _ = clap_err.print();
            ExitCode::SUCCESS
        }
        Err(err) => {
            eprintln!("error: {err}");
            ExitCode::FAILURE
        }
    }
}

async fn execute() -> Result<(), CliError> {
    let args = Args::parse(env::args_os())?;
    let addr = IpcAddr::resolve_for_cli();
    commands::dispatch(args, &addr).await
}
