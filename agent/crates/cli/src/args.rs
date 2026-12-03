use std::ffi::OsString;

use clap::error::{ContextKind, ContextValue, ErrorKind};
use clap::{Parser, Subcommand};
use thiserror::Error;

/// `flowloom` CLI 参数解析错误。
#[derive(Debug, Error)]
pub enum ArgsError {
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
}

impl From<clap::Error> for ArgsError {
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

// 使用普通注释与显式 help 属性，避免中文注释混入 `--help` 英文输出。
#[derive(Debug, Parser, PartialEq, Eq)]
#[command(
    name = "flowloom",
    about = "Flowloom agent CLI",
    arg_required_else_help = true
)]
pub struct Args {
    #[command(subcommand)]
    pub command: Command,
}

#[derive(Debug, Subcommand, PartialEq, Eq)]
pub enum Command {
    #[command(about = "Register this agent with Flowloom Core via flowloomd")]
    Register {
        #[arg(
            long,
            value_name = "URL",
            help = "Flowloom Core base URL (persisted to <home>/config.toml)"
        )]
        url: String,

        #[arg(
            long,
            value_name = "TOKEN",
            help = "One-time registration token created in Flowloom Core"
        )]
        token: String,
    },
}

impl Args {
    /// 解析 CLI 命令行参数，并在解析后校验非空约束。
    pub fn parse<I, T>(args: I) -> Result<Self, ArgsError>
    where
        I: IntoIterator<Item = T>,
        T: Into<OsString> + Clone,
    {
        let parsed = <Self as Parser>::try_parse_from(args).map_err(ArgsError::from)?;
        match &parsed.command {
            Command::Register { url, token } => {
                if url.trim().is_empty() {
                    return Err(ArgsError::EmptyArgument("--url"));
                }
                if token.trim().is_empty() {
                    return Err(ArgsError::EmptyArgument("--token"));
                }
            }
        }
        Ok(parsed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_register_command() {
        let parsed = Args::parse([
            "flowloom",
            "register",
            "--url",
            "https://flowloom.example.com",
            "--token",
            "tok_12345",
        ])
        .unwrap();

        assert_eq!(
            parsed,
            Args {
                command: Command::Register {
                    url: "https://flowloom.example.com".to_string(),
                    token: "tok_12345".to_string(),
                }
            }
        );
    }

    #[test]
    fn errors_when_url_or_token_missing() {
        assert!(matches!(
            Args::parse([
                "flowloom",
                "register",
                "--url",
                "https://flowloom.example.com"
            ]),
            Err(ArgsError::MissingArgument(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "register", "--token", "tok_12345"]),
            Err(ArgsError::MissingArgument(_))
        ));
    }

    #[test]
    fn errors_when_url_or_token_empty() {
        assert!(matches!(
            Args::parse([
                "flowloom",
                "register",
                "--url",
                "   ",
                "--token",
                "tok_12345"
            ]),
            Err(ArgsError::EmptyArgument("--url"))
        ));
        assert!(matches!(
            Args::parse([
                "flowloom",
                "register",
                "--url",
                "https://flowloom.example.com",
                "--token",
                ""
            ]),
            Err(ArgsError::EmptyArgument("--token"))
        ));
    }

    #[test]
    fn captures_help_request() {
        assert!(matches!(
            Args::parse(["flowloom", "--help"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "register", "--help"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
    }
}
