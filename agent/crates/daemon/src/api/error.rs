use thiserror::Error;

use crate::config::ConfigError;

/// Flowloom Core Agent 接口约定的业务响应码。
pub mod code {
    /// 请求处理成功。
    pub const OK: &str = "OK";
    /// 设备指纹与服务端记录不一致，要求客户端同步最新设备元数据。
    pub const FINGERPRINT_MISMATCH: &str = "FINGERPRINT_MISMATCH";
    /// 设备在服务端不存在（例如已被管理员移除）。
    pub const AGENT_NOT_FOUND: &str = "AGENT_NOT_FOUND";
}

/// 调用 Flowloom Core HTTP / WebSocket API 过程中产生的错误。
#[derive(Debug, Error)]
pub enum ApiError {
    /// 一次性注册 Token 格式非法。
    #[error("invalid registration token: {0}")]
    InvalidToken(&'static str),

    /// 本地设备标签或元数据配置不合法。
    #[error(transparent)]
    InvalidMetadata(#[from] ConfigError),

    /// 与 Core 的 HTTP 通信失败。
    #[error("HTTP request to Flowloom Core failed: {0}")]
    Http(#[from] reqwest::Error),

    /// WebSocket 传输或协议错误。
    #[error("WebSocket error with Flowloom Core: {0}")]
    WebSocket(#[from] tokio_tungstenite::tungstenite::Error),

    /// Core 返回非成功状态码或业务错误码。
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

    /// AES-256-GCM 解密服务端密文载荷失败。
    #[error("failed to decrypt encrypted payload from Core")]
    PayloadDecryptionFailed,

    /// AES-256-GCM 加密客户端帧失败。
    #[error("failed to encrypt payload for Core")]
    PayloadEncryptionFailed,

    /// 解密后的挑战串不是合法 UTF-8 文本。
    #[error("decrypted Core challenge is not valid UTF-8")]
    InvalidChallengeUtf8,

    /// JSON 序列化失败。
    #[error("JSON serialization error: {0}")]
    Serialization(#[from] serde_json::Error),
}

impl ApiError {
    /// 判断错误是否为 Core 返回的指定业务错误码。
    pub(crate) fn is_core_code(&self, expected: &str) -> bool {
        matches!(
            self,
            Self::CoreRejected {
                code: Some(actual),
                ..
            } if actual == expected
        )
    }
}

fn format_core_rejected(endpoint: &str, http_status: u16, code: Option<&str>) -> String {
    match code {
        Some(code) => format!("Core rejected {endpoint} (HTTP {http_status}, code={code})"),
        None => format!("Core rejected {endpoint} (HTTP {http_status})"),
    }
}
