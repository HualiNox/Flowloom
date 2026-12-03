use std::ffi::OsString;
use std::path::PathBuf;

use clap::Parser;

use crate::error::CliError;

/// `flowloomd` 命令行参数。
#[derive(Parser, Debug, PartialEq, Eq)]
#[command(version, about, long_about = None)]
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
