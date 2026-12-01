use clap::error::{ContextKind, ContextValue, ErrorKind};
use thiserror::Error;

/// `flowloomd` 命令行参数解析错误。
#[derive(Debug, Error)]
pub enum CliError {
    /// 缺少 `--home <DIR>` 参数。
    #[error("missing required argument --home <DIR>")]
    MissingHome,

    /// `--home` 传入了空字符串或纯空白。
    #[error("--home must not be empty")]
    EmptyHome,

    /// 传入了未定义的命令行参数。
    #[error("unknown argument: {0}")]
    UnknownArgument(String),

    /// 其他参数格式或取值错误。
    #[error("invalid argument: {0}")]
    InvalidArgument(String),

    /// `--help` 或 `--version` 触发的正常退出信息。
    #[error(transparent)]
    HelpOrVersion(clap::Error),
}

impl From<clap::Error> for CliError {
    fn from(err: clap::Error) -> Self {
        match err.kind() {
            ErrorKind::DisplayHelp | ErrorKind::DisplayVersion => Self::HelpOrVersion(err),
            ErrorKind::MissingRequiredArgument => Self::MissingHome,
            ErrorKind::UnknownArgument => {
                let arg = match err.get(ContextKind::InvalidArg) {
                    Some(ContextValue::String(s)) => s.clone(),
                    _ => first_error_line(&err),
                };
                Self::UnknownArgument(arg)
            }
            ErrorKind::InvalidValue
                if matches!(
                    err.get(ContextKind::InvalidValue),
                    Some(ContextValue::String(s)) if s.is_empty()
                ) =>
            {
                Self::EmptyHome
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
