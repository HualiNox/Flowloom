use std::path::PathBuf;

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

/// 持久化配置文件（`config.toml`）读写与校验错误。
#[derive(Debug, Error)]
pub enum ConfigError {
    /// Core URL 格式不合法或不受支持。
    #[error("invalid Core URL '{url}': {reason}")]
    InvalidCoreUrl { url: String, reason: String },

    /// 解析已有 `config.toml` 失败。
    #[error("failed to parse config file {}: {source}", path.display())]
    ParseConfig {
        path: PathBuf,
        #[source]
        source: toml::de::Error,
    },

    /// 序列化 `config.toml` 失败。
    #[error("failed to serialize config.toml: {0}")]
    SerializeConfig(#[from] toml::ser::Error),

    /// 底层配置文件读写错误。
    #[error("config I/O error: {0}")]
    Io(#[from] std::io::Error),
}

/// 设备密钥初始化与加载错误。
#[derive(Debug, Error)]
pub enum IdentityError {
    /// 密钥目录中仅存在部分密钥文件，拒绝自动覆盖。
    #[error("incomplete key files in {}: refusing to overwrite partial identity", dir.display())]
    PartialKeyFiles { dir: PathBuf },

    /// 密钥文件内容不是合法的无填充 Base64URL 编码。
    #[error("invalid Base64URL encoding in key file {}: {source}", path.display())]
    InvalidKeyEncoding {
        path: PathBuf,
        #[source]
        source: base64::DecodeError,
    },

    /// 解码后的密钥长度不等于 32 字节。
    #[error("invalid key length in {} (expected 32 bytes, got {len})", path.display())]
    InvalidKeyLength { path: PathBuf, len: usize },

    /// 公钥与私钥推导结果不一致，或为全零无效公钥。
    #[error("mismatched or invalid {kind} public key in {}", path.display())]
    InvalidPublicKey { kind: &'static str, path: PathBuf },

    /// 底层文件系统读写错误。
    #[error("identity I/O error: {0}")]
    Io(#[from] std::io::Error),
}
