//! CLI 子命令分发与执行模块。

pub mod register;
pub mod tag;
pub mod update;

use agent_core::IpcAddr;
use thiserror::Error;

use crate::args::{Args, ArgsError, Command};
use crate::ipc::IpcClientError;

/// `flowloom` CLI 执行期顶层错误。
#[derive(Debug, Error)]
pub enum CliError {
    /// 命令行参数解析错误。
    #[error(transparent)]
    Args(#[from] ArgsError),

    /// 本地 IPC 通信错误。
    #[error(transparent)]
    Ipc(#[from] IpcClientError),

    /// `register` 子命令执行错误。
    #[error(transparent)]
    Register(#[from] register::RegisterError),

    /// `tag` 子命令执行错误。
    #[error(transparent)]
    Tag(#[from] tag::TagError),

    /// `update` 子命令执行错误。
    #[error(transparent)]
    Update(#[from] update::UpdateError),
}

/// 按解析后的子命令分发执行。
pub async fn dispatch(args: Args, addr: &IpcAddr) -> Result<(), CliError> {
    match args.command {
        Command::Register { url, token } => register::execute(addr, url, token)
            .await
            .map_err(CliError::from),
        Command::Tag { action } => tag::execute(addr, action).await.map_err(CliError::from),
        Command::Update {
            check,
            channel,
            version,
            force,
            no_restart,
        } => update::execute(
            addr,
            update::UpdateOptions {
                check,
                channel,
                version,
                force,
                no_restart,
            },
        )
        .await
        .map_err(CliError::from),
    }
}
