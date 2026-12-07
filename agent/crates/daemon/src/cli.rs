use std::ffi::OsString;
use std::path::PathBuf;

use clap::Parser;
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

/// `flowloomd` 命令行参数。
#[derive(Parser, Debug, PartialEq, Eq)]
#[command(version = agent_core::AGENT_VERSION, about, long_about = None)]
pub struct Args {
    #[arg(long, value_name = "DIR", help = "Flowloom agent home directory")]
    pub home: PathBuf,
}

impl Args {
    /// 解析命令行参数并将 `clap` 错误转换为 [`CliError`]。
    pub fn parse<I, T>(cli_args: I) -> Result<Self, CliError>
    where
        I: IntoIterator<Item = T>,
        T: Into<OsString> + Clone,
    {
        let args = Self::try_parse_from(cli_args)?;
        if args.home.as_os_str().is_empty()
            || args.home.to_str().is_some_and(|s| s.trim().is_empty())
        {
            return Err(CliError::EmptyHome);
        }
        Ok(args)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_required_home_dir() {
        let args = Args::parse(["flowloomd", "--home", "/var/lib/flowloom"]).unwrap();
        assert_eq!(args.home, PathBuf::from("/var/lib/flowloom"));
    }

    #[test]
    fn errors_when_home_is_missing() {
        let err = Args::parse(["flowloomd"]).unwrap_err();
        assert!(matches!(err, CliError::MissingHome));
    }

    #[test]
    fn errors_when_home_is_empty() {
        let err_empty = Args::parse(["flowloomd", "--home", ""]).unwrap_err();
        assert!(matches!(err_empty, CliError::EmptyHome));

        let err_blank = Args::parse(["flowloomd", "--home", "   "]).unwrap_err();
        assert!(matches!(err_blank, CliError::EmptyHome));
    }

    #[test]
    fn errors_on_unknown_argument() {
        let err = Args::parse(["flowloomd", "--home", "/tmp", "--unknown"]).unwrap_err();
        assert!(matches!(err, CliError::UnknownArgument(ref arg) if arg == "--unknown"));
    }

    #[test]
    fn captures_help_request() {
        let err = Args::parse(["flowloomd", "--help"]).unwrap_err();
        assert!(matches!(err, CliError::HelpOrVersion(_)));
    }
}
