use std::ffi::OsString;

use clap::error::{ContextKind, ContextValue, ErrorKind};
use clap::{Parser, Subcommand, ValueEnum};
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

// Agent 自更新追踪的发布通道。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, ValueEnum)]
pub enum UpdateChannel {
    #[default]
    #[value(help = "Latest stable GitHub Release")]
    Stable,
    #[value(help = "Rolling dev build or latest GitHub Pre-release")]
    Dev,
}

impl UpdateChannel {
    /// 返回小写通道名称，用于日志、输出与环境变量比对。
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Stable => "stable",
            Self::Dev => "dev",
        }
    }
}

// 使用普通注释与显式 help 属性，避免中文注释混入 `--help` 英文输出。
#[derive(Debug, Parser, PartialEq, Eq)]
#[command(
    name = "flowloom",
    version = agent_core::AGENT_VERSION,
    about = "Flowloom agent CLI",
    arg_required_else_help = true
)]
pub struct Args {
    #[command(subcommand)]
    pub command: Command,
}

#[derive(Debug, Subcommand, PartialEq, Eq)]
pub enum Command {
    #[command(about = "Register this agent with Flowloom Core")]
    Register {
        #[arg(long, value_name = "URL", help = "Flowloom Core server URL")]
        url: String,

        #[arg(long, value_name = "TOKEN", help = "One-time registration token")]
        token: String,
    },

    #[command(about = "Manage agent tags", arg_required_else_help = true)]
    Tag {
        #[command(subcommand)]
        action: TagAction,
    },

    #[command(
        visible_alias = "upgrade",
        about = "Update flowloom and flowloomd from GitHub Releases"
    )]
    Update {
        #[arg(long, help = "Check for updates without downloading or installing")]
        check: bool,

        #[arg(
            long,
            value_enum,
            value_name = "CHANNEL",
            conflicts_with = "version",
            help = "Update channel to track: stable or dev (env: FLOWLOOM_UPDATE_CHANNEL)"
        )]
        channel: Option<UpdateChannel>,

        #[arg(
            long,
            value_name = "VERSION",
            help = "Install a specific release version (e.g. 1.0.2)"
        )]
        version: Option<String>,

        #[arg(
            long,
            help = "Reinstall even if already on the target version, or bypass package-manager checks"
        )]
        force: bool,

        #[arg(
            long,
            help = "Do not restart running flowloomd after replacing binaries"
        )]
        no_restart: bool,
    },
}

#[derive(Debug, Subcommand, PartialEq, Eq)]
pub enum TagAction {
    #[command(about = "Add one or more tags")]
    Add {
        #[arg(
            value_name = "TAG",
            required = true,
            num_args = 1..,
            help = "Tags to add (space or comma-separated)"
        )]
        tags: Vec<String>,
    },

    #[command(visible_alias = "rm", about = "Remove one or more tags")]
    Remove {
        #[arg(
            value_name = "TAG",
            required = true,
            num_args = 1..,
            help = "Tags to remove (space or comma-separated)"
        )]
        tags: Vec<String>,
    },

    #[command(visible_alias = "replace", about = "Replace all tags")]
    Set {
        #[arg(
            value_name = "TAG",
            num_args = 1..,
            required_unless_present = "clear",
            help = "Tags to set (space or comma-separated)"
        )]
        tags: Vec<String>,

        #[arg(long, conflicts_with = "tags", help = "Remove all existing tags")]
        clear: bool,
    },
}

impl Args {
    /// 解析 CLI 命令行参数，并在解析后校验非空与格式约束、拆分 `,` 分隔的标签列表。
    pub fn parse<I, T>(args: I) -> Result<Self, ArgsError>
    where
        I: IntoIterator<Item = T>,
        T: Into<OsString> + Clone,
    {
        let mut parsed = <Self as Parser>::try_parse_from(args).map_err(ArgsError::from)?;
        match &mut parsed.command {
            Command::Register { url, token } => {
                if url.trim().is_empty() {
                    return Err(ArgsError::EmptyArgument("--url"));
                }
                if token.trim().is_empty() {
                    return Err(ArgsError::EmptyArgument("--token"));
                }
            }
            Command::Tag { action } => match action {
                TagAction::Add { tags } | TagAction::Remove { tags } => {
                    *tags = parse_tag_args(tags)?;
                }
                TagAction::Set { tags, clear } => {
                    if !*clear {
                        *tags = parse_tag_args(tags)?;
                    }
                }
            },
            Command::Update { version, .. } => {
                if let Some(raw) = version {
                    let trimmed = raw.trim();
                    if trimmed.is_empty() {
                        return Err(ArgsError::EmptyArgument("--version"));
                    }
                    if trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..") {
                        return Err(ArgsError::InvalidArgument(format!(
                            "invalid version: {raw}"
                        )));
                    }
                    *raw = trimmed.to_string();
                }
            }
        }
        Ok(parsed)
    }
}

fn parse_tag_args(raw_args: &[String]) -> Result<Vec<String>, ArgsError> {
    let mut parsed = Vec::new();
    for raw in raw_args {
        if raw.chars().any(char::is_control) {
            return Err(ArgsError::InvalidArgument(
                "tag items must not contain control characters".to_string(),
            ));
        }
        for part in raw.split(',') {
            let trimmed = part.trim();
            if trimmed.is_empty() {
                return Err(ArgsError::EmptyArgument("TAG"));
            }
            parsed.push(trimmed.to_string());
        }
    }
    Ok(parsed)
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
    fn parses_tag_add_remove_and_set_commands() {
        let added = Args::parse(["flowloom", "tag", "add", "edge, gpu", "prod"]).unwrap();
        assert_eq!(
            added,
            Args {
                command: Command::Tag {
                    action: TagAction::Add {
                        tags: vec!["edge".to_string(), "gpu".to_string(), "prod".to_string()],
                    }
                }
            }
        );

        let removed = Args::parse(["flowloom", "tag", "rm", "gpu,edge"]).unwrap();
        assert_eq!(
            removed,
            Args {
                command: Command::Tag {
                    action: TagAction::Remove {
                        tags: vec!["gpu".to_string(), "edge".to_string()],
                    }
                }
            }
        );

        let replaced = Args::parse(["flowloom", "tag", "replace", "canary,arm64"]).unwrap();
        assert_eq!(
            replaced,
            Args {
                command: Command::Tag {
                    action: TagAction::Set {
                        tags: vec!["canary".to_string(), "arm64".to_string()],
                        clear: false,
                    }
                }
            }
        );

        let cleared = Args::parse(["flowloom", "tag", "set", "--clear"]).unwrap();
        assert_eq!(
            cleared,
            Args {
                command: Command::Tag {
                    action: TagAction::Set {
                        tags: Vec::new(),
                        clear: true,
                    }
                }
            }
        );
    }

    #[test]
    fn parses_update_command_and_alias() {
        let default_update = Args::parse(["flowloom", "update"]).unwrap();
        assert_eq!(
            default_update,
            Args {
                command: Command::Update {
                    check: false,
                    channel: None,
                    version: None,
                    force: false,
                    no_restart: false,
                }
            }
        );

        let dev_update =
            Args::parse(["flowloom", "update", "--channel", "dev", "--check"]).unwrap();
        assert_eq!(
            dev_update,
            Args {
                command: Command::Update {
                    check: true,
                    channel: Some(UpdateChannel::Dev),
                    version: None,
                    force: false,
                    no_restart: false,
                }
            }
        );

        let pinned_upgrade = Args::parse([
            "flowloom",
            "upgrade",
            "--check",
            "--version",
            " v1.0.2 ",
            "--force",
            "--no-restart",
        ])
        .unwrap();
        assert_eq!(
            pinned_upgrade,
            Args {
                command: Command::Update {
                    check: true,
                    channel: None,
                    version: Some("v1.0.2".to_string()),
                    force: true,
                    no_restart: true,
                }
            }
        );
    }

    #[test]
    fn rejects_invalid_update_version_and_channel_conflicts() {
        assert!(matches!(
            Args::parse(["flowloom", "update", "--version", "   "]),
            Err(ArgsError::EmptyArgument("--version"))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "update", "--version", "../1.0.1"]),
            Err(ArgsError::InvalidArgument(_))
        ));
        assert!(matches!(
            Args::parse([
                "flowloom",
                "update",
                "--channel",
                "dev",
                "--version",
                "1.0.2"
            ]),
            Err(ArgsError::InvalidArgument(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "update", "--channel", "nightly"]),
            Err(ArgsError::InvalidArgument(_))
        ));
    }

    #[test]
    fn rejects_invalid_tag_arguments() {
        assert!(matches!(
            Args::parse(["flowloom", "tag", "add"]),
            Err(ArgsError::MissingArgument(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "set"]),
            Err(ArgsError::MissingArgument(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "add", "   "]),
            Err(ArgsError::EmptyArgument("TAG"))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "add", "a,,b"]),
            Err(ArgsError::EmptyArgument("TAG"))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "set", "a,"]),
            Err(ArgsError::EmptyArgument("TAG"))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "set", ","]),
            Err(ArgsError::EmptyArgument("TAG"))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "set", "--clear", "edge"]),
            Err(ArgsError::InvalidArgument(_))
        ));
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
    fn captures_help_and_version_requests() {
        assert!(matches!(
            Args::parse(["flowloom", "--help"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "--version"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "register", "--help"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "tag", "--help"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "update", "--help"]),
            Err(ArgsError::HelpOrVersion(_))
        ));
    }
}
