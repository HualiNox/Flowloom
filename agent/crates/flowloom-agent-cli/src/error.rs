use clap::error::{ContextKind, ContextValue, ErrorKind};
use thiserror::Error;

/// `flowloom` CLI 参数解析与命令执行错误。
#[derive(Debug, Error)]
pub enum CliError {
    /// 缺少必需的命令行参数或子命令。
    #[error("{0}")]
    MissingArgument(String),

    /// 必填参数为空或纯空白。
    #[error("{0} must not be empty")]
    EmptyArgument(&'static str),

    /// 传入了未定义的命令行参数。
    #[error("unknown argument: {0}")]
    UnknownArgument(String),

    /// 其他参数格式或取值错误。
    #[error("invalid argument: {0}")]
    InvalidArgument(String),

    /// `--help` 或 `--version` 触发的正常退出信息。
    #[error(transparent)]
    HelpOrVersion(clap::Error),

    /// 连接本地 `flowloomd` 守护进程失败。
    #[error("failed to connect to flowloomd at {addr}: {source} (is flowloomd running?)")]
    ConnectDaemon {
        addr: String,
        #[source]
        source: flowloom_agent_core::IpcError,
    },

    /// IPC 通信底层读写失败。
    #[error("IPC I/O error: {0}")]
    Ipc(#[from] std::io::Error),

    /// IPC 协议消息序列化/反序列化异常。
    #[error("invalid response from flowloomd: {0}")]
    Protocol(String),

    /// 守护进程返回注册失败。
    #[error("{0}")]
    RegisterFailed(String),
}

impl From<clap::Error> for CliError {
    fn from(err: clap::Error) -> Self {
        match err.kind() {
            ErrorKind::DisplayHelp
            | ErrorKind::DisplayVersion
            | ErrorKind::DisplayHelpOnMissingArgumentOrSubcommand => Self::HelpOrVersion(err),
            ErrorKind::MissingRequiredArgument => Self::MissingArgument(first_error_line(&err)),
            ErrorKind::UnknownArgument => {
                let arg = match err.get(ContextKind::InvalidArg) {
                    Some(ContextValue::String(s)) => s.clone(),
                    _ => first_error_line(&err),
                };
                Self::UnknownArgument(arg)
            }
            _ => Self::InvalidArgument(first_error_line(&err)),
        }
    }
}

fn first_error_line(err: &clap::Error) -> String {
    let msg: String = err.to_string();
    let first = msg.lines().next().unwrap_or(&msg);
    first.strip_prefix("error: ").unwrap_or(first).to_string()
}
