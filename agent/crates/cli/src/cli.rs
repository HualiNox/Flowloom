use std::ffi::OsString;

use clap::{Parser, Subcommand};

use crate::error::CliError;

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
    pub fn parse<I, T>(args: I) -> Result<Self, CliError>
    where
        I: IntoIterator<Item = T>,
        T: Into<OsString> + Clone,
    {
        let parsed = <Self as Parser>::try_parse_from(args).map_err(CliError::from)?;
        match &parsed.command {
            Command::Register { url, token } => {
                if url.trim().is_empty() {
                    return Err(CliError::EmptyArgument("--url"));
                }
                if token.trim().is_empty() {
                    return Err(CliError::EmptyArgument("--token"));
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
            Err(CliError::MissingArgument(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "register", "--token", "tok_12345"]),
            Err(CliError::MissingArgument(_))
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
            Err(CliError::EmptyArgument("--url"))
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
            Err(CliError::EmptyArgument("--token"))
        ));
    }

    #[test]
    fn captures_help_request() {
        assert!(matches!(
            Args::parse(["flowloom", "--help"]),
            Err(CliError::HelpOrVersion(_))
        ));
        assert!(matches!(
            Args::parse(["flowloom", "register", "--help"]),
            Err(CliError::HelpOrVersion(_))
        ));
    }
}
