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

    /// 设备标签不合法。
    #[error("invalid device tag: {0}")]
    InvalidTag(&'static str),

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

/// 向 Flowloom Core 注册设备过程中产生的错误。
#[derive(Debug, Error)]
pub enum RegistrationError {
    /// 一次性注册 Token 格式非法。
    #[error("invalid registration token: {0}")]
    InvalidToken(&'static str),

    /// 配置文件保存或 URL 校验失败。
    #[error(transparent)]
    Config(#[from] ConfigError),

    /// 本地密钥初始化或加载失败。
    #[error(transparent)]
    Identity(#[from] IdentityError),

    /// 与 Core 的 HTTP 通信失败。
    #[error("HTTP request to Flowloom Core failed: {0}")]
    Http(#[from] reqwest::Error),

    /// Core 返回非成功 HTTP 状态码。
    #[error("{}", format_core_rejected(endpoint, *http_status, code.as_deref()))]
    CoreRejected {
        endpoint: &'static str,
        http_status: u16,
        code: Option<String>,
    },

    /// Core 响应缺少必需的 HTTP 响应头。
    #[error("missing response header '{header}' from Core")]
    MissingResponseHeader { header: &'static str },

    /// Core 响应头格式或编码不合法。
    #[error("invalid response header '{header}' from Core: {detail}")]
    InvalidResponseHeader {
        header: &'static str,
        detail: String,
    },

    /// Core 返回体结构或字段值不符合协议预期。
    #[error("invalid response from Core ({endpoint}): {detail}")]
    InvalidCoreResponse {
        endpoint: &'static str,
        detail: String,
    },

    /// X25519 密钥协商得到的共享秘密为全零。
    #[error("X25519 key agreement produced an all-zero shared secret")]
    ZeroSharedSecret,

    /// AES-256-GCM 解密挑战失败。
    #[error("failed to decrypt Core registration challenge")]
    ChallengeDecryptionFailed,

    /// 解密后的挑战串不是合法 UTF-8 文本。
    #[error("decrypted Core challenge is not valid UTF-8")]
    InvalidChallengeUtf8,

    /// JSON 序列化失败。
    #[error("JSON serialization error: {0}")]
    Serialization(#[from] serde_json::Error),

    /// 阻塞初始化任务执行异常。
    #[error("background initialization task failed: {0}")]
    TaskJoin(String),
}

fn format_core_rejected(endpoint: &str, http_status: u16, code: Option<&str>) -> String {
    match code {
        Some(code) => format!("Core rejected {endpoint} (HTTP {http_status}, code={code})"),
        None => format!("Core rejected {endpoint} (HTTP {http_status})"),
    }
}
