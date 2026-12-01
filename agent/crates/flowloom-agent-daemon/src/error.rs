use clap::error::{ContextKind, ContextValue, ErrorKind};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum CliError {
    #[error("missing required argument --home <DIR>")]
    MissingHome,

    #[error("--home must not be empty")]
    EmptyHome,

    #[error("unknown argument: {0}")]
    UnknownArgument(String),

    #[error("invalid argument: {0}")]
    InvalidArgument(String),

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
